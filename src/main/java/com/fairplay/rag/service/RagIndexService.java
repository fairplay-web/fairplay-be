package com.fairplay.rag.service;

import static com.fairplay.rag.entity.RagDocumentIndex.EXECUTION_TIMEOUT;

import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.rag.entity.RagDocumentIndex;
import com.fairplay.rag.dto.RagKeywordTokens;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.entity.RagDocumentIndex.Status;
import com.fairplay.rag.repository.RagChunkRepository;
import com.fairplay.rag.repository.RagIndexRepository;
import com.fairplay.rag.service.RagDocumentReader.Document;
import com.fairplay.rag.service.RagDocumentReader.DocumentFailure;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RagIndexService {
    private static final int DATABASE_TIMEOUT_SECONDS = 5;
    private final RagIndexRepository ragIndexRepository;
    private final RagChunkRepository ragChunkRepository;
    private final DeliverableRepository deliverableRepository;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    @Transactional
    public void scheduleCurrentVersion(Deliverable source) {
        LocalDateTime now = now();
        var index =
                ragIndexRepository.findByDeliverableIdForUpdate(source.getId())
                        .orElseGet(
                                () ->
                                        new RagDocumentIndex(
                                                source.getId(),
                                                source.getVersion(),
                                                RagDocumentReader.supports(source),
                                                now));
        index.schedule(source.getVersion(), RagDocumentReader.supports(source), now);
        ragIndexRepository.saveAndFlush(index);
        ragChunkRepository.deleteIndexedContent(source.getId());
    }

    @Transactional(timeout = DATABASE_TIMEOUT_SECONDS)
    public Execution claim() {
        limitDatabaseWait(Duration.ofSeconds(DATABASE_TIMEOUT_SECONDS));
        for (long deliverableId : ragIndexRepository.findNextPendingIds(now())) {
            var index = ragIndexRepository.findByDeliverableIdForUpdate(deliverableId).orElse(null);
            if (index == null
                    || index.getStatus() != Status.PREPARING
                    || index.getExecutionId() != null
                    || index.getNextAttemptAt().isAfter(now())) continue;
            Deliverable source = deliverableRepository.findById(deliverableId).orElse(null);
            if (source == null) return null;
            if (index.getSourceVersion() != source.getVersion()) {
                index.schedule(source.getVersion(), RagDocumentReader.supports(source), now());
                return null;
            }
            UUID executionId = index.claim(now());
            return new Execution(
                    deliverableId, source.getVersion(), executionId, index.getStartedAt(), source);
        }
        return null;
    }

    @Transactional(timeout = DATABASE_TIMEOUT_SECONDS)
    public void publishCurrentVersion(
            Execution execution, Document document, List<float[]> embeddings,
            List<RagKeywordTokens> keywordTokens) {
        RagIndexCancellation.checkInterrupted();
        Duration remaining = Duration.between(now(), execution.startedAt().plus(EXECUTION_TIMEOUT));
        if (remaining.isNegative() || remaining.isZero())
            throw new DocumentFailure(FailureCode.INDEX_TIMEOUT);
        limitDatabaseWait(remaining);
        // 원본 쓰기와 같은 순서로 잠근다. 모델 호출 중에는 이 잠금을 유지하지 않는다.
        var source = deliverableRepository.findByIdForUpdate(execution.deliverableId()).orElse(null);
        if (source == null || source.getVersion() != execution.sourceVersion()) return;
        var index = ragIndexRepository.findByDeliverableIdForUpdate(execution.deliverableId()).orElse(null);
        if (index == null || !index.matches(execution.executionId(), execution.sourceVersion()))
            return;
        if (!index.getStartedAt().plus(EXECUTION_TIMEOUT).isAfter(now())) {
            index.fail(FailureCode.INDEX_TIMEOUT, false, Duration.ZERO, now());
            return;
        }
        ragChunkRepository.deleteIndexedContent(execution.deliverableId());
        ragChunkRepository.saveVersionChunks(
                execution.deliverableId(), execution.sourceVersion(), document.chunks(), embeddings, keywordTokens);
        ragChunkRepository.savePdfPages(execution.deliverableId(), execution.sourceVersion(), document.pages());
        if (document.docxText() != null)
            ragChunkRepository.saveDocxText(execution.deliverableId(), execution.sourceVersion(), document.docxText());
        RagIndexCancellation.checkInterrupted();
        if (!execution.startedAt().plus(EXECUTION_TIMEOUT).isAfter(now()))
            throw new DocumentFailure(FailureCode.INDEX_TIMEOUT);
        index.complete(now());
    }

    @Transactional(timeout = DATABASE_TIMEOUT_SECONDS)
    public void fail(
            Execution execution, FailureCode failure, boolean retryable, Duration retryAfter) {
        limitDatabaseWait(Duration.ofSeconds(DATABASE_TIMEOUT_SECONDS));
        var index = ragIndexRepository.findByDeliverableIdForUpdate(execution.deliverableId()).orElse(null);
        if (index == null || !index.matches(execution.executionId(), execution.sourceVersion()))
            return;
        if (!index.getStartedAt().plus(EXECUTION_TIMEOUT).isAfter(now())) {
            failure = FailureCode.INDEX_TIMEOUT;
            retryable = false;
        }
        index.fail(failure, retryable, retryAfter, now());
    }

    @Transactional(timeout = DATABASE_TIMEOUT_SECONDS)
    public void recoverInterrupted() {
        limitDatabaseWait(Duration.ofSeconds(DATABASE_TIMEOUT_SECONDS));
        for (long deliverableId : ragIndexRepository.interruptedIds()) {
            var index = ragIndexRepository.findByDeliverableIdForUpdate(deliverableId).orElse(null);
            if (index != null && index.getExecutionId() != null)
                index.fail(FailureCode.INDEX_INTERRUPTED, false, Duration.ZERO, now());
        }
    }

    @Transactional(timeout = DATABASE_TIMEOUT_SECONDS)
    public void expire() {
        limitDatabaseWait(Duration.ofSeconds(DATABASE_TIMEOUT_SECONDS));
        for (long deliverableId : ragIndexRepository.expiredIds(now().minus(EXECUTION_TIMEOUT))) {
            var index = ragIndexRepository.findByDeliverableIdForUpdate(deliverableId).orElse(null);
            if (index != null
                    && index.getExecutionId() != null
                    && !index.getStartedAt().plus(EXECUTION_TIMEOUT).isAfter(now()))
                index.fail(FailureCode.INDEX_TIMEOUT, false, Duration.ZERO, now());
        }
    }

    @Transactional(readOnly = true, timeout = DATABASE_TIMEOUT_SECONDS)
    public boolean isCurrentExecution(Execution execution) {
        RagIndexCancellation.checkInterrupted();
        limitDatabaseWait(Duration.ofSeconds(DATABASE_TIMEOUT_SECONDS));
        return deliverableRepository
                        .findById(execution.deliverableId())
                        .map(source -> source.getVersion() == execution.sourceVersion())
                        .orElse(false)
                && ragIndexRepository.findById(execution.deliverableId())
                        .map(
                                index ->
                                        index.matches(
                                                execution.executionId(), execution.sourceVersion()))
                        .orElse(false);
    }

    private void limitDatabaseWait(Duration remaining) {
        String timeout = Math.max(1, Math.min(DATABASE_TIMEOUT_SECONDS * 1000L, remaining.toMillis())) + "ms";
        // SET LOCAL 설정은 이 트랜잭션에만 적용하여 업무 요청의 연결에는 남기지 않는다.
        jdbcTemplate.queryForMap("""
                SELECT set_config('lock_timeout', ?, true) AS lock_timeout,
                       set_config('statement_timeout', ?, true) AS statement_timeout
                """, timeout, timeout);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    public record Execution(
            long deliverableId,
            long sourceVersion,
            UUID executionId,
            LocalDateTime startedAt,
            Deliverable source) {}
}
