package com.fairplay.rag.repository;

import com.fairplay.rag.entity.RagDocumentIndex;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface RagIndexRepository extends JpaRepository<RagDocumentIndex, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from RagDocumentIndex i where i.deliverableId=:deliverableId")
    Optional<RagDocumentIndex> findByDeliverableIdForUpdate(Long deliverableId);

    @Query(
            value =
                    "SELECT deliverable_id FROM rag_document_indexes WHERE status='PREPARING' AND"
                            + " execution_id IS NULL AND next_attempt_at<=:now ORDER BY"
                            + " next_attempt_at,deliverable_id LIMIT 1",
            nativeQuery = true)
    List<Long> findNextPendingIds(LocalDateTime now);

    @Query(
            "select i.deliverableId from RagDocumentIndex i where i.executionId is not null and"
                    + " i.startedAt<=:cutoff")
    List<Long> expiredIds(LocalDateTime cutoff);

    @Query(
            "select i.deliverableId from RagDocumentIndex i where i.executionId is not null order"
                    + " by i.deliverableId")
    List<Long> interruptedIds();
}
