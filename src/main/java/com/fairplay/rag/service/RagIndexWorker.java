package com.fairplay.rag.service;

import static com.fairplay.rag.entity.RagDocumentIndex.EXECUTION_TIMEOUT;

import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.service.RagTextSplitter.Chunk;
import com.fairplay.rag.service.RagIndexService.Execution;
import com.fairplay.rag.service.RagDocumentReader.DocumentFailure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionTimedOutException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ScheduledFuture;

@Component
public class RagIndexWorker {
    private static final Logger log = LoggerFactory.getLogger(RagIndexWorker.class);
    private static final int MAX_BATCH_CHUNKS = 16;
    private static final int MAX_BATCH_BYTES = 32 * 1024;
    private final RagIndexService ragIndexService;
    private final RagDocumentReader ragDocumentReader;
    private final RagKeywordIndexService ragKeywordIndexService;
    private final OpenAiRagClient openAiRagClient;
    private final RagProperties ragProperties;
    private final ThreadPoolTaskExecutor ragIndexExecutor;
    private final TaskScheduler ragIndexTimeoutScheduler;
    private final Clock clock;
    private volatile boolean startupRecoveryComplete;
    private volatile RunningIndex runningIndex;

    public RagIndexWorker(
            RagIndexService ragIndexService,
            RagDocumentReader ragDocumentReader,
            RagKeywordIndexService ragKeywordIndexService,
            OpenAiRagClient openAiRagClient,
            RagProperties ragProperties,
            @Qualifier("ragIndexExecutor") ThreadPoolTaskExecutor ragIndexExecutor,
            @Qualifier("ragIndexTimeoutScheduler") TaskScheduler ragIndexTimeoutScheduler,
            Clock clock) {
        this.ragIndexService = ragIndexService;
        this.ragDocumentReader = ragDocumentReader;
        this.ragKeywordIndexService = ragKeywordIndexService;
        this.openAiRagClient = openAiRagClient;
        this.ragProperties = ragProperties;
        this.ragIndexExecutor = ragIndexExecutor;
        this.ragIndexTimeoutScheduler = ragIndexTimeoutScheduler;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterrupted() {
        ragIndexService.recoverInterrupted();
        startupRecoveryComplete = true;
    }

    @Scheduled(
            scheduler = "ragScheduler",
            initialDelayString = "${app.rag.poll-delay:1000}",
            fixedDelayString = "${app.rag.poll-delay:1000}")
    public void dispatch() {
        if (!startupRecoveryComplete) return;
        RunningIndex activeIndex = runningIndex;
        if (activeIndex != null && !activeIndex.execution.startedAt().plus(EXECUTION_TIMEOUT)
                .isAfter(LocalDateTime.now(clock))) activeIndex.interruptForTimeout();
        ragIndexService.expire();
        if (!ragProperties.isAvailable() || ragIndexExecutor.getActiveCount() != 0) return;
        try {
            ragIndexExecutor.execute(this::processOne);
        } catch (TaskRejectedException busy) {
            /* 다음 주기에 선점한다. */
        }
    }

    public synchronized boolean processOne() {
        if (!ragProperties.isAvailable()) return false;
        var execution = ragIndexService.claim();
        if (execution == null) return false;
        var activeIndex = new RunningIndex(execution, Thread.currentThread());
        runningIndex = activeIndex;
        ScheduledFuture<?> timeoutTask = null;
        RuntimeException processingFailure = null;
        try {
            Duration remaining = Duration.between(LocalDateTime.now(clock), execution.startedAt().plus(EXECUTION_TIMEOUT));
            timeoutTask = ragIndexTimeoutScheduler.schedule(activeIndex::interruptForTimeout,
                    ragIndexTimeoutScheduler.getClock().instant().plus(remaining.isNegative() ? Duration.ZERO : remaining));
            indexCurrentVersion(execution);
        } catch (RuntimeException failure) {
            processingFailure = failure;
        } finally {
            activeIndex.finish();
            if (timeoutTask != null) timeoutTask.cancel(false);
            runningIndex = null;
        }
        // 중단 플래그를 소비한 뒤 별도 트랜잭션으로 실패를 저장한다.
        boolean interrupted = Thread.interrupted();
        try {
            if (activeIndex.hasTimedOut) {
                ragIndexService.fail(execution, FailureCode.INDEX_TIMEOUT, false, Duration.ZERO);
            } else if (interrupted || processingFailure instanceof CancellationException) {
                ragIndexService.fail(execution, FailureCode.INDEX_INTERRUPTED, false, Duration.ZERO);
            } else if (processingFailure != null) {
                failExecution(execution, processingFailure);
            }
        } finally {
            if (interrupted && !activeIndex.hasTimedOut) Thread.currentThread().interrupt();
        }
        return true;
    }

    private void failExecution(Execution execution, RuntimeException failure) {
        if (failure instanceof DocumentFailure documentFailure) {
            log.info(
                    "RAG index failed deliverableId={} code={}",
                    execution.deliverableId(),
                    documentFailure.code());
            ragIndexService.fail(execution, documentFailure.code(), false, Duration.ZERO);
        } else if (failure instanceof RagProviderFailure providerFailure) {
            FailureCode code =
                    switch (providerFailure.getKind()) {
                        case TIMEOUT -> FailureCode.INDEX_TIMEOUT;
                        case INVALID_RESPONSE -> FailureCode.INVALID_EMBEDDING_RESPONSE;
                        case UNAVAILABLE -> FailureCode.UPSTREAM_UNAVAILABLE;
                    };
            log.warn(
                    "RAG index provider failure deliverableId={} code={} retryable={}",
                    execution.deliverableId(),
                    code,
                    providerFailure.isRetryable());
            ragIndexService.fail(execution, code, providerFailure.isRetryable(), providerFailure.getRetryAfter());
        } else {
            boolean storageFailure = failure instanceof DataAccessException || failure instanceof TransactionException;
            boolean retryable = failure instanceof TransientDataAccessException
                    || failure instanceof RecoverableDataAccessException
                    || failure instanceof DataAccessResourceFailureException
                    || failure instanceof CannotCreateTransactionException
                    || failure instanceof TransactionTimedOutException;
            FailureCode code = storageFailure ? FailureCode.INDEX_STORAGE_ERROR : FailureCode.INDEX_INTERNAL_ERROR;
            Throwable rootCause = NestedExceptionUtils.getMostSpecificCause(failure);
            // DB 오류 메시지에는 본문·벡터가 포함될 수 있어 원인 유형과 스택 위치만 남긴다.
            log.error(
                    "RAG index failure deliverableId={} code={} retryable={} exception={} rootCause={} stackTrace={}",
                    execution.deliverableId(),
                    code, retryable, failure.getClass().getName(), rootCause.getClass().getName(),
                    Arrays.toString(rootCause.getStackTrace()));
            ragIndexService.fail(execution, code, retryable, Duration.ZERO);
        }
    }

    private void indexCurrentVersion(Execution execution) {
        RagIndexCancellation.checkInterrupted();
        var document = ragDocumentReader.read(execution.source());
        List<Chunk> chunks = document.chunks();
        var embeddings = new ArrayList<float[]>();
        int nextChunkIndex = 0;
        while (nextChunkIndex < chunks.size()) {
            RagIndexCancellation.checkInterrupted();
            if (!ragIndexService.isCurrentExecution(execution)) return;
            long remainingMillis =
                    Duration.between(
                                    LocalDateTime.now(clock),
                                    execution.startedAt().plus(EXECUTION_TIMEOUT))
                            .toMillis();
            if (remainingMillis <= 0) {
                throw new DocumentFailure(FailureCode.INDEX_TIMEOUT);
            }
            List<String> batch =
                    nextEmbeddingBatch(execution.source().getTitle(), chunks, nextChunkIndex);
            Duration timeout =
                    Duration.ofMillis(
                            Math.min(
                                    OpenAiRagClient.EMBEDDING_TIMEOUT.toMillis(), remainingMillis));
            embeddings.addAll(openAiRagClient.embed(batch, timeout));
            nextChunkIndex += batch.size();
        }
        var keywordTokens = ragKeywordIndexService.prepare(execution.source().getTitle(), chunks);
        RagIndexCancellation.checkInterrupted();
        ragIndexService.publishCurrentVersion(execution, document, embeddings, keywordTokens);
    }

    private List<String> nextEmbeddingBatch(String title, List<Chunk> chunks, int startIndex) {
        var batch = new ArrayList<String>();
        int batchBytes = 0;
        for (int chunkIndex = startIndex;
                chunkIndex < chunks.size() && batch.size() < MAX_BATCH_CHUNKS;
                chunkIndex++) {
            String text = RagEmbeddingText.format(title, chunks.get(chunkIndex));
            int chunkBytes = text.getBytes(StandardCharsets.UTF_8).length;
            if (batchBytes + chunkBytes > MAX_BATCH_BYTES) break;
            batch.add(text);
            batchBytes += chunkBytes;
        }
        return List.copyOf(batch);
    }

    private static final class RunningIndex {
        private final Execution execution;
        private final Thread executionThread;
        private boolean isFinished;
        private boolean hasTimedOut;

        private RunningIndex(Execution execution, Thread executionThread) {
            this.execution = execution;
            this.executionThread = executionThread;
        }

        private synchronized void interruptForTimeout() {
            if (isFinished) return;
            hasTimedOut = true;
            executionThread.interrupt();
        }

        private synchronized void finish() {
            // 타이머가 이미 반환된 풀 스레드나 다음 작업을 중단하지 않도록 직렬화한다.
            isFinished = true;
        }
    }
}
