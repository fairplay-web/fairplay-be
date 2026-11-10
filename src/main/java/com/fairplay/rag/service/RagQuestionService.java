package com.fairplay.rag.service;

import static com.fairplay.rag.service.RagRequestLimiter.QUESTION_TIMEOUT;

import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.dto.RagIndexStatusResponse;
import com.fairplay.rag.dto.RagQuestionResponse;
import com.fairplay.rag.dto.RagQuestionRequest.Message;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.entity.DeliverableType;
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
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class RagQuestionService {
    private static final Logger log = LoggerFactory.getLogger(RagQuestionService.class);
    private final RagAccess access;
    private final RagConversation conversation;
    private final DeliverableRepository deliverables;
    private final RagProperties properties;
    private final RagChunkRepository chunks;
    private final RagRequestLimiter limiter;
    private final OpenAiRagClient client;
    private final RagPrompt prompt;
    private final RagReranker reranker;
    private final RagAnswerValidator validator;
    private final ThreadPoolTaskExecutor executor;

    public RagQuestionService(
            RagAccess access,
            RagConversation conversation,
            DeliverableRepository deliverables,
            RagProperties properties,
            RagChunkRepository chunks,
            RagRequestLimiter limiter,
            OpenAiRagClient client,
            RagPrompt prompt,
            RagReranker reranker,
            RagAnswerValidator validator,
            @Qualifier("ragQuestionExecutor") ThreadPoolTaskExecutor executor) {
        this.access = access;
        this.conversation = conversation;
        this.deliverables = deliverables;
        this.properties = properties;
        this.chunks = chunks;
        this.limiter = limiter;
        this.client = client;
        this.prompt = prompt;
        this.reranker = reranker;
        this.validator = validator;
        this.executor = executor;
    }

    public RagQuestionResponse answer(UUID userId, long teamId, String question) {
        return answer(userId, teamId, question, List.of());
    }

    public RagQuestionResponse answer(UUID userId, long teamId, String question, List<Message> history) {
        long deadline = System.nanoTime() + QUESTION_TIMEOUT.toNanos();
        access.requireReadAccess(userId, teamId);
        if (!properties.isAvailable()) throw RagException.unavailable();
        if (chunks.countReadyByTeamId(teamId) == 0) {
            access.requireReadAccess(userId, teamId);
            remainingTimeout(deadline, QUESTION_TIMEOUT);
            return RagQuestionResponse.unavailable(teamId, "NO_READY_SOURCES");
        }
        try (var lease = limiter.acquire(userId)) {
            Future<RagQuestionResponse> response;
            try {
                response =
                        executor.submit(() -> execute(userId, teamId, question, history, deadline, lease));
            } catch (TaskRejectedException busy) {
                throw RagException.busy();
            }
            try {
                return response.get(
                        remainingTimeout(deadline, QUESTION_TIMEOUT).toNanos(),
                        TimeUnit.NANOSECONDS);
            } catch (TimeoutException timeout) {
                response.cancel(true);
                throw RagException.timeout();
            } catch (InterruptedException interrupted) {
                response.cancel(true);
                Thread.currentThread().interrupt();
                throw RagException.timeout();
            } catch (ExecutionException failure) {
                if (failure.getCause() instanceof RuntimeException cause) throw cause;
                throw RagException.unavailable();
            } finally {
                if (!response.isDone()) response.cancel(true);
            }
        }
    }

    private RagQuestionResponse execute(
            UUID userId,
            long teamId,
            String question,
            List<Message> history,
            long deadline,
            RagRequestLimiter.Lease lease) {
        try {
            access.requireReadAccess(userId, teamId);
            long began = System.nanoTime();
            lease.markExternalCallStarted();
            var resolution = conversation.resolve(question, history, remainingTimeout(deadline, Duration.ofSeconds(10)));
            access.requireReadAccess(userId, teamId);
            if (resolution.clarification() != null) {
                remainingTimeout(deadline, QUESTION_TIMEOUT);
                return RagQuestionResponse.clarify(teamId, resolution.clarification());
            }
            question = resolution.question();
            float[] questionEmbedding =
                    client.embed(
                                    List.of(question),
                                    remainingTimeout(deadline, OpenAiRagClient.EMBEDDING_TIMEOUT))
                            .getFirst();
            long embeddedAt = System.nanoTime();
            var sourceGroups = chunks.searchCurrentSources(teamId, userId, question, questionEmbedding);
            long searchedAt = System.nanoTime();
            if (sourceGroups.isEmpty()) {
                access.requireReadAccess(userId, teamId);
                remainingTimeout(deadline, QUESTION_TIMEOUT);
                return RagQuestionResponse.unavailable(teamId, "NO_EVIDENCE");
            }
            var rankingInput = reranker.prepare(question, sourceGroups);
            var rankingSources = rankingInput.groups().values().stream()
                    .flatMap(group -> group.sources().stream()).toList();
            access.recheck(userId, teamId, rankingSources);
            var rankedGroups = reranker.rank(rankingInput, remainingTimeout(deadline, RagReranker.TIMEOUT));
            access.recheck(userId, teamId, rankingSources);
            long rankedAt = System.nanoTime();
            var input = prompt.prepare(question, rankedGroups);
            access.recheck(userId, teamId, rankingSources);
            long inputGroupCount = input.sourcesById().values().stream()
                    .map(source -> source.content()).distinct().count();
            var sourceVersions = input.sourcesById().values().stream()
                    .map(source -> source.deliverableId() + ":" + source.deliverableVersion())
                    .distinct().toList();
            log.info("RAG input teamId={} candidateGroups={} rerankGroups={} selectedGroups={} inputGroups={} inputSources={} sources={}",
                    teamId, sourceGroups.size(), rankingInput.groups().size(), rankedGroups.size(),
                    inputGroupCount, input.sourcesById().size(), sourceVersions);
            long generationStarted = System.nanoTime();
            String rawAnswer =
                    client.answer(
                            input.body(),
                            remainingTimeout(deadline, OpenAiRagClient.GENERATION_TIMEOUT));
            long generatedAt = System.nanoTime();
            var validated = validator.validate(teamId, rawAnswer, input);
            var originals = deliverables.findAllById(validated.references().stream()
                    .map(RagQuestionResponse.Reference::deliverableId).distinct().toList()).stream()
                    .collect(Collectors.toMap(source -> source.getId(), source -> source));
            var references = validated.references().stream().map(reference -> {
                var source = originals.get(reference.deliverableId());
                if (source == null || source.getVersion() != reference.deliverableVersion()) throw RagException.sourceChanged();
                String filename = source.getOriginalFilename();
                String format = source.getType() == DeliverableType.TEXT ? "TEXT"
                        : filename.substring(filename.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
                return reference.withFormat(format);
            }).toList();
            var answer = new RagQuestionResponse(teamId, validated.answerable(), validated.reason(), null,
                    validated.parts(), references, validated.limitations());
            access.recheck(userId, teamId, rankingSources);
            remainingTimeout(deadline, QUESTION_TIMEOUT);
            log.info("RAG answer teamId={} answerable={} references={} embeddingMs={} searchMs={} rerankMs={} generationMs={} elapsedMs={} citationValidated=true",
                    teamId, answer.answerable(), answer.references().size(),
                    (embeddedAt - began) / 1_000_000, (searchedAt - embeddedAt) / 1_000_000,
                    (rankedAt - searchedAt) / 1_000_000, (generatedAt - generationStarted) / 1_000_000,
                    (System.nanoTime() - began) / 1_000_000);
            return answer;
        } catch (RagProviderFailure failure) {
            log.warn("RAG question provider failure teamId={} kind={}", teamId, failure.getKind());
            throw switch (failure.getKind()) {
                case TIMEOUT -> RagException.timeout();
                case INVALID_RESPONSE -> RagException.invalidResponse();
                case UNAVAILABLE -> RagException.unavailable();
            };
        }
    }

    private Duration remainingTimeout(long deadline, Duration maximumTimeout) {
        long remainingNanos = deadline - System.nanoTime();
        if (remainingNanos <= 0) throw RagException.timeout();
        return Duration.ofNanos(Math.min(remainingNanos, maximumTimeout.toNanos()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RagIndexStatusResponse status(UUID userId, long teamId, int page, int size) {
        access.requireReadAccess(userId, teamId);
        return chunks.summarizeIndexStatus(teamId, properties.isAvailable(), page, size);
    }
}
