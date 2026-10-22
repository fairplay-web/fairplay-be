package com.fairplay.rag.service;

import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;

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
    private final RagIndexService indexes;
    private final RagDocumentReader reader;
    private final OpenAiRagClient client;
    private final RagProperties properties;
    private final ThreadPoolTaskExecutor executor;
    private final Clock clock;
    private volatile boolean startupRecoveryComplete;

    public RagIndexWorker(
            RagIndexService indexes,
            RagDocumentReader reader,
            OpenAiRagClient client,
            RagProperties properties,
            @Qualifier("ragIndexExecutor") ThreadPoolTaskExecutor executor,
            Clock clock) {
        this.indexes = indexes;
        this.reader = reader;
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
            var prepared = reader.read(execution.source());
            var vectors = new ArrayList<float[]>();
            int offset = 0;
            while (offset < prepared.size()) {
                if (!indexes.isCurrentExecution(execution)) return true;
                long millis =
                        Duration.between(
                                        LocalDateTime.now(clock),
                                        execution.startedAt().plusSeconds(120))
                                .toMillis();
                if (millis <= 0) {
                    indexes.fail(execution, FailureCode.INDEX_TIMEOUT, false, Duration.ZERO);
                    return true;
                }
                var batch = new ArrayList<String>();
                int bytes = 0;
                while (offset < prepared.size() && batch.size() < 16) {
                    String text = prepared.get(offset).content();
                    int size = text.getBytes(StandardCharsets.UTF_8).length;
                    if (bytes + size > 32768) break;
                    batch.add(text);
                    bytes += size;
                    offset++;
                }
                vectors.addAll(
                        client.embed(
                                List.copyOf(batch), Duration.ofMillis(Math.min(10000, millis))));
            }
            if (Thread.currentThread().isInterrupted()) {
                indexes.fail(execution, FailureCode.INDEX_INTERRUPTED, false, Duration.ZERO);
                return true;
            }
            indexes.publishCurrentVersion(execution, prepared, vectors);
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
}
