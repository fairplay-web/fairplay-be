package com.fairplay.rag.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Getter;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Entity
@Table(name = "rag_document_indexes")
public class RagDocumentIndex {
    public static final Duration EXECUTION_TIMEOUT = Duration.ofSeconds(120);
    private static final int MAX_ATTEMPTS = 3;
    private static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(10);
    private static final Duration SECOND_RETRY_DELAY = Duration.ofSeconds(60);

    public enum Status {
        PREPARING,
        READY,
        FAILED,
        UNSUPPORTED
    }

    public enum FailureCode {
        DOCUMENT_LIMIT_EXCEEDED,
        INVALID_TEXT,
        EMPTY_TEXT,
        UPSTREAM_UNAVAILABLE,
        INDEX_STORAGE_ERROR,
        INDEX_INTERNAL_ERROR,
        INDEX_TIMEOUT,
        INDEX_INTERRUPTED,
        INVALID_EMBEDDING_RESPONSE
    }

    @Id private Long deliverableId;

    @Column(nullable = false)
    private long sourceVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(length = 40)
    private FailureCode failureCode;

    private UUID executionId;

    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private LocalDateTime nextAttemptAt;

    private LocalDateTime startedAt;

    @Column(nullable = false)
    private LocalDateTime updatedAt;

    protected RagDocumentIndex() {}

    public RagDocumentIndex(
            Long deliverableId, long sourceVersion, boolean supported, LocalDateTime now) {
        this.deliverableId = deliverableId;
        schedule(sourceVersion, supported, now);
    }

    public void schedule(long sourceVersion, boolean supported, LocalDateTime now) {
        this.sourceVersion = sourceVersion;
        status = supported ? Status.PREPARING : Status.UNSUPPORTED;
        failureCode = null;
        executionId = null;
        startedAt = null;
        attempts = 0;
        nextAttemptAt = now;
        updatedAt = now;
    }

    public UUID claim(LocalDateTime now) {
        executionId = UUID.randomUUID();
        startedAt = now;
        updatedAt = now;
        attempts++;
        return executionId;
    }

    public boolean matches(UUID expectedExecutionId, long expectedSourceVersion) {
        return status == Status.PREPARING
                && expectedExecutionId.equals(executionId)
                && sourceVersion == expectedSourceVersion;
    }

    public void complete(LocalDateTime now) {
        status = Status.READY;
        executionId = null;
        updatedAt = now;
    }

    public void fail(
            FailureCode failure, boolean retryable, Duration retryAfter, LocalDateTime now) {
        executionId = null;
        startedAt = null;
        updatedAt = now;
        if (retryable && attempts < MAX_ATTEMPTS) {
            Duration delay = attempts == 1 ? FIRST_RETRY_DELAY : SECOND_RETRY_DELAY;
            nextAttemptAt = now.plus(retryAfter.compareTo(delay) > 0 ? retryAfter : delay);
        } else {
            status = Status.FAILED;
            failureCode = failure;
        }
    }
}
