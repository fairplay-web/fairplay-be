package com.fairplay.rag.service;

import com.fairplay.rag.exception.RagException;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class RagRequestLimiter {
    public static final Duration QUESTION_TIMEOUT = Duration.ofSeconds(45);
    public static final int MAX_CONCURRENT_QUESTIONS = 2;
    private static final Duration RATE_LIMIT_WINDOW = Duration.ofSeconds(60);
    private static final int MAX_USER_REQUESTS_PER_WINDOW = 5;
    private final Clock clock;
    private final Map<UUID, Lease> activeExecutions = new HashMap<>();
    private final Map<UUID, ArrayDeque<Instant>> externalCallStarts = new HashMap<>();

    public synchronized Lease acquire(UUID userId) {
        Instant now = clock.instant();
        activeExecutions.values().removeIf(lease -> !lease.expiresAt.isAfter(now));
        externalCallStarts
                .values()
                .forEach(
                        history -> {
                            while (!history.isEmpty()
                                    && !history.getFirst().plus(RATE_LIMIT_WINDOW).isAfter(now))
                                history.removeFirst();
                        });
        externalCallStarts.entrySet().removeIf(entry -> entry.getValue().isEmpty());
        if (activeExecutions.containsKey(userId)) throw RagException.of("RAG_IN_PROGRESS");
        if (externalCallStarts.getOrDefault(userId, new ArrayDeque<>()).size()
                >= MAX_USER_REQUESTS_PER_WINDOW) throw RagException.of("RAG_RATE_LIMITED");
        if (activeExecutions.size() >= MAX_CONCURRENT_QUESTIONS) throw RagException.of("RAG_BUSY");
        Lease lease = new Lease(userId, now.plus(QUESTION_TIMEOUT));
        activeExecutions.put(userId, lease);
        return lease;
    }

    public final class Lease implements AutoCloseable {
        private final UUID userId;
        private final Instant expiresAt;
        private boolean externalCallStarted;

        private Lease(UUID userId, Instant expiresAt) {
            this.userId = userId;
            this.expiresAt = expiresAt;
        }

        public void markExternalCallStarted() {
            synchronized (RagRequestLimiter.this) {
                if (activeExecutions.get(userId) != this || !expiresAt.isAfter(clock.instant()))
                    throw RagException.of("RAG_TIMEOUT");
                if (!externalCallStarted) {
                    externalCallStarts
                            .computeIfAbsent(userId, key -> new ArrayDeque<>())
                            .add(clock.instant());
                    externalCallStarted = true;
                }
            }
        }

        @Override
        public void close() {
            synchronized (RagRequestLimiter.this) {
                activeExecutions.remove(userId, this);
            }
        }
    }
}
