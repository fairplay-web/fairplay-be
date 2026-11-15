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

import lombok.RequiredArgsConstructor;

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
    private final RagIndexRepository ragIndexRepository;
    private final RagChunkRepository ragChunkRepository;
    private final DeliverableRepository deliverableRepository;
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

    @Transactional
    public Execution claim() {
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

    @Transactional
    public void publishCurrentVersion(
            Execution execution, Document document, List<float[]> embeddings,
            List<RagKeywordTokens> keywordTokens) {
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
        index.complete(now());
    }

    @Transactional
    public void fail(
            Execution execution, FailureCode failure, boolean retryable, Duration retryAfter) {
        var index = ragIndexRepository.findByDeliverableIdForUpdate(execution.deliverableId()).orElse(null);
        if (index == null || !index.matches(execution.executionId(), execution.sourceVersion()))
            return;
        if (!index.getStartedAt().plus(EXECUTION_TIMEOUT).isAfter(now())) {
            failure = FailureCode.INDEX_TIMEOUT;
            retryable = false;
        }
        index.fail(failure, retryable, retryAfter, now());
    }

    @Transactional
    public void recoverInterrupted() {
        for (long deliverableId : ragIndexRepository.interruptedIds()) {
            var index = ragIndexRepository.findByDeliverableIdForUpdate(deliverableId).orElse(null);
            if (index != null && index.getExecutionId() != null)
                index.fail(FailureCode.INDEX_INTERRUPTED, false, Duration.ZERO, now());
        }
    }

    @Transactional
    public void expire() {
        for (long deliverableId : ragIndexRepository.expiredIds(now().minus(EXECUTION_TIMEOUT))) {
            var index = ragIndexRepository.findByDeliverableIdForUpdate(deliverableId).orElse(null);
            if (index != null
                    && index.getExecutionId() != null
                    && !index.getStartedAt().plus(EXECUTION_TIMEOUT).isAfter(now()))
                index.fail(FailureCode.INDEX_TIMEOUT, false, Duration.ZERO, now());
        }
    }

    public boolean isCurrentExecution(Execution execution) {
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
