package com.fairplay.rag.client;

import lombok.Getter;

import java.time.Duration;

@Getter
public class RagProviderFailure extends RuntimeException {
    public enum Kind {
        UNAVAILABLE,
        TIMEOUT,
        INVALID_RESPONSE
    }

    private final Kind kind;
    private final boolean retryable;
    private final Duration retryAfter;

    public RagProviderFailure(Kind kind, boolean retryable, Duration retryAfter, Throwable cause) {
        super("RAG 제공자 처리 실패", cause);
        this.kind = kind;
        this.retryable = retryable;
        this.retryAfter = retryAfter;
    }

    public static RagProviderFailure invalid() {
        return new RagProviderFailure(Kind.INVALID_RESPONSE, false, Duration.ZERO, null);
    }
}
