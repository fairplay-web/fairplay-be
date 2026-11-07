package com.fairplay.rag.service;

import static com.fairplay.rag.entity.RagDocumentIndex.EXECUTION_TIMEOUT;

import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.service.RagDocumentReader.Chunk;
import com.fairplay.rag.service.RagIndexService.Execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Component
public class RagIndexWorker {
    private static final Logger log = LoggerFactory.getLogger(RagIndexWorker.class);
    private static final int MAX_BATCH_CHUNKS = 16;
    private static final int MAX_BATCH_BYTES = 32 * 1024;
    private final RagIndexService indexes;
    private final RagDocumentReader reader;
    private final RagKeywordIndexService keywordIndex;
    private final OpenAiRagClient client;
    private final RagProperties properties;
    private final ThreadPoolTaskExecutor executor;
    private final Clock clock;
    private volatile boolean startupRecoveryComplete;

    public RagIndexWorker(
            RagIndexService indexes,
            RagDocumentReader reader,
            RagKeywordIndexService keywordIndex,
            OpenAiRagClient client,
            RagProperties properties,
            @Qualifier("ragIndexExecutor") ThreadPoolTaskExecutor executor,
            Clock clock) {
        this.indexes = indexes;
        this.reader = reader;
        this.keywordIndex = keywordIndex;
        this.client = client;
        this.properties = properties;
        this.executor = executor;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterrupted() {
        indexes.recoverInterrupted();
        startupRecoveryComplete = true;
    }

    @Scheduled(
            scheduler = "ragScheduler",
            initialDelayString = "${app.rag.poll-delay:1000}",
            fixedDelayString = "${app.rag.poll-delay:1000}")
    public void dispatch() {
        if (!startupRecoveryComplete) return;
        indexes.expire();
        if (!properties.isAvailable() || executor.getActiveCount() != 0) return;
        try {
            executor.execute(this::processOne);
        } catch (TaskRejectedException busy) {
            /* 다음 주기에 선점한다. */
        }
    }

    public boolean processOne() {
        if (!properties.isAvailable()) return false;
        var execution = indexes.claim();
        if (execution == null) return false;
        try {
            indexCurrentVersion(execution);
        } catch (RagDocumentReader.DocumentFailure failure) {
            log.info(
                    "RAG index failed deliverableId={} code={}",
                    execution.deliverableId(),
                    failure.code());
            indexes.fail(execution, failure.code(), false, Duration.ZERO);
        } catch (RagProviderFailure failure) {
            FailureCode code =
                    switch (failure.getKind()) {
                        case TIMEOUT -> FailureCode.INDEX_TIMEOUT;
                        case INVALID_RESPONSE -> FailureCode.INVALID_EMBEDDING_RESPONSE;
                        case UNAVAILABLE -> FailureCode.UPSTREAM_UNAVAILABLE;
                    };
            log.warn(
                    "RAG index provider failure deliverableId={} code={} retryable={}",
                    execution.deliverableId(),
                    code,
                    failure.isRetryable());
            indexes.fail(execution, code, failure.isRetryable(), failure.getRetryAfter());
        } catch (RuntimeException failure) {
            log.error(
                    "RAG index failure deliverableId={} exception={}",
                    execution.deliverableId(),
                    failure.getClass().getName());
            indexes.fail(execution, FailureCode.UPSTREAM_UNAVAILABLE, false, Duration.ZERO);
        }
        return true;
    }

    private void indexCurrentVersion(Execution execution) {
        var document = reader.read(execution.source());
        List<Chunk> chunks = document.chunks();
        var embeddings = new ArrayList<float[]>();
        int nextChunkIndex = 0;
        while (nextChunkIndex < chunks.size()) {
            if (!indexes.isCurrentExecution(execution)) return;
            long remainingMillis =
                    Duration.between(
                                    LocalDateTime.now(clock),
                                    execution.startedAt().plus(EXECUTION_TIMEOUT))
                            .toMillis();
            if (remainingMillis <= 0) {
                indexes.fail(execution, FailureCode.INDEX_TIMEOUT, false, Duration.ZERO);
                return;
            }
            List<String> batch =
                    nextEmbeddingBatch(execution.source().getTitle(), chunks, nextChunkIndex);
            Duration timeout =
                    Duration.ofMillis(
                            Math.min(
                                    OpenAiRagClient.EMBEDDING_TIMEOUT.toMillis(), remainingMillis));
            embeddings.addAll(client.embed(batch, timeout));
            nextChunkIndex += batch.size();
        }
        var keywordTokens = keywordIndex.prepare(execution.source().getTitle(), chunks);
        if (Thread.currentThread().isInterrupted()) {
            indexes.fail(execution, FailureCode.INDEX_INTERRUPTED, false, Duration.ZERO);
            return;
        }
        indexes.publishCurrentVersion(execution, document, embeddings, keywordTokens);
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
}
