package com.fairplay.rag.service;

import com.fairplay.rag.exception.RagException;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class RagRequestLimiter {
    private final Clock clock;
    private final Map<UUID, Lease> active = new HashMap<>();
    private final Map<UUID, ArrayDeque<Instant>> starts = new HashMap<>();

    public synchronized Lease acquire(UUID userId) {
        Instant now = clock.instant();
        active.values().removeIf(lease -> !lease.expiresAt.isAfter(now));
        starts.values()
                .forEach(
                        history -> {
                            while (!history.isEmpty()
                                    && !history.getFirst().plusSeconds(60).isAfter(now))
                                history.removeFirst();
                        });
        starts.entrySet().removeIf(entry -> entry.getValue().isEmpty());
        if (active.containsKey(userId)) throw RagException.of("RAG_IN_PROGRESS");
        if (starts.getOrDefault(userId, new ArrayDeque<>()).size() >= 5)
            throw RagException.of("RAG_RATE_LIMITED");
        if (active.size() >= 2) throw RagException.of("RAG_BUSY");
        Lease lease = new Lease(userId, now.plusSeconds(45));
        active.put(userId, lease);
        return lease;
    }

    public final class Lease implements AutoCloseable {
        private final UUID userId;
        private final Instant expiresAt;
        private boolean started;

        private Lease(UUID userId, Instant expiresAt) {
            this.userId = userId;
            this.expiresAt = expiresAt;
        }

        public void markExternalCallStarted() {
            synchronized (RagRequestLimiter.this) {
                if (active.get(userId) != this || !expiresAt.isAfter(clock.instant()))
                    throw RagException.of("RAG_TIMEOUT");
                if (!started) {
                    starts.computeIfAbsent(userId, key -> new ArrayDeque<>()).add(clock.instant());
                    started = true;
                }
            }
        }

        @Override
        public void close() {
            synchronized (RagRequestLimiter.this) {
                active.remove(userId, this);
            }
        }
    }
}
