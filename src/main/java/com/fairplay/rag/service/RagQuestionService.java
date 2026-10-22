package com.fairplay.rag.service;

import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.dto.RagIndexStatusResponse;
import com.fairplay.rag.dto.RagQuestionResponse;
import com.fairplay.rag.exception.RagException;
import com.fairplay.rag.repository.RagChunkRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class RagQuestionService {
    private static final Logger log = LoggerFactory.getLogger(RagQuestionService.class);
    private final RagAccess access;
    private final RagProperties properties;
    private final RagChunkRepository chunks;
    private final RagRequestLimiter limiter;
    private final OpenAiRagClient client;
    private final RagPrompt prompt;
    private final RagAnswerValidator validator;
    private final ThreadPoolTaskExecutor executor;

    public RagQuestionService(
            RagAccess access,
            RagProperties properties,
            RagChunkRepository chunks,
            RagRequestLimiter limiter,
            OpenAiRagClient client,
            RagPrompt prompt,
            RagAnswerValidator validator,
            @Qualifier("ragQuestionExecutor") ThreadPoolTaskExecutor executor) {
        this.access = access;
        this.properties = properties;
        this.chunks = chunks;
        this.limiter = limiter;
        this.client = client;
        this.prompt = prompt;
        this.validator = validator;
        this.executor = executor;
    }

    public RagQuestionResponse answer(UUID userId, long teamId, String question) {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        access.requireApprovedTeamMember(userId, teamId);
        if (!properties.isAvailable()) throw RagException.of("RAG_UNAVAILABLE");
        if (chunks.countReadyByTeamId(teamId) == 0) {
            access.requireApprovedTeamMember(userId, teamId);
            remaining(deadline, 45);
            return RagQuestionResponse.unavailable(teamId, "NO_READY_SOURCES");
        }
        try (var lease = limiter.acquire(userId)) {
            Future<RagQuestionResponse> response;
            try {
                response =
                        executor.submit(() -> execute(userId, teamId, question, deadline, lease));
            } catch (TaskRejectedException busy) {
                throw RagException.of("RAG_BUSY");
            }
            try {
                return response.get(remaining(deadline, 45).toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException timeout) {
                response.cancel(true);
                throw RagException.of("RAG_TIMEOUT");
            } catch (InterruptedException interrupted) {
                response.cancel(true);
                Thread.currentThread().interrupt();
                throw RagException.of("RAG_TIMEOUT");
            } catch (ExecutionException failure) {
                if (failure.getCause() instanceof RuntimeException cause) throw cause;
                throw RagException.of("RAG_UNAVAILABLE");
            } finally {
                if (!response.isDone()) response.cancel(true);
            }
        }
    }

    private RagQuestionResponse execute(
            UUID userId,
            long teamId,
            String question,
            long deadline,
            RagRequestLimiter.Lease lease) {
        try {
            access.requireApprovedTeamMember(userId, teamId);
            lease.markExternalCallStarted();
            float[] vector = client.embed(List.of(question), remaining(deadline, 10)).getFirst();
            var sources = chunks.searchCurrentSources(teamId, userId, vector);
            log.info("RAG search teamId={} resultCount={}", teamId, sources.size());
            if (sources.isEmpty()) {
                access.requireApprovedTeamMember(userId, teamId);
                remaining(deadline, 45);
                return RagQuestionResponse.unavailable(teamId, "NO_RELEVANT_SOURCES");
            }
            var input = prompt.prepare(question, sources);
            access.recheck(userId, teamId, input.sources());
            String raw = client.answer(input.body(), remaining(deadline, 30));
            var answer = validator.validate(teamId, raw, input.sources());
            access.recheck(userId, teamId, input.sources());
            remaining(deadline, 45);
            return answer;
        } catch (RagProviderFailure failure) {
            log.warn("RAG question provider failure teamId={} kind={}", teamId, failure.getKind());
            throw RagException.of(
                    switch (failure.getKind()) {
                        case TIMEOUT -> "RAG_TIMEOUT";
                        case INVALID_RESPONSE -> "RAG_INVALID_RESPONSE";
                        case UNAVAILABLE -> "RAG_UNAVAILABLE";
                    });
        }
    }

    private Duration remaining(long deadline, long maximumSeconds) {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) throw RagException.of("RAG_TIMEOUT");
        return Duration.ofNanos(Math.min(nanos, Duration.ofSeconds(maximumSeconds).toNanos()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RagIndexStatusResponse status(UUID userId, long teamId, int page, int size) {
        access.requireApprovedTeamMember(userId, teamId);
        return chunks.summarizeIndexStatus(teamId, properties.isAvailable(), page, size);
    }
}
