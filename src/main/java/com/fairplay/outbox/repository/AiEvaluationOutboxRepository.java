package com.fairplay.outbox.repository;

import com.fairplay.outbox.entity.AiEvaluationOutboxEvent;
import jakarta.persistence.LockModeType;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AiEvaluationOutboxRepository extends JpaRepository<AiEvaluationOutboxEvent, Long> {
    interface ClaimedEvaluation {
        Long getEvaluationId();
        Long getTaskId();
        int getAttempts();
        String getModel();
        String getSupportedExtensions();
        long getMaxInputBytes();
    }
    interface ExecutionState {
        Long getApprovalId();
        int getAttempts();
    }

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select event from AiEvaluationOutboxEvent event where event.approvalId = :approvalId")
    Optional<AiEvaluationOutboxEvent> findByApprovalIdForUpdate(@Param("approvalId") Long approvalId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE outbox_events
            SET status = 'QUEUED', attempts = 0, available_at = :now,
                lease_token = NULL, lease_until = NULL, updated_at = :now
            WHERE id = :outboxId AND status = 'FINISHED'
            """, nativeQuery = true)
    int requeueForManualRetry(@Param("outboxId") Long outboxId, @Param("now") OffsetDateTime now);

    // 팀 잠금 전에 후보만 찾고, 실제 실행 조건은 행 잠금을 얻을 때 다시 확인한다.
    @Query(value = """
            SELECT event.id
            FROM outbox_events event
            JOIN task_approvals approval ON approval.id = event.approval_id
            JOIN tasks task ON task.id = approval.task_id
            JOIN teams team ON team.id = task.team_id
            JOIN task_ai_evaluations evaluation
                ON evaluation.approval_id = event.approval_id AND evaluation.status = 'PENDING'
            WHERE event.status = 'QUEUED' AND event.available_at <= :now
                AND approval.status = 'APPROVED' AND task.status = 'DONE'
                AND NOT EXISTS (
                    SELECT 1 FROM team_deletion_requests deletion_request
                    WHERE deletion_request.team_id = team.id AND NOT deletion_request.cancelled
                        AND deletion_request.target_membership_version = team.membership_version
                )
            ORDER BY event.available_at, event.id
            LIMIT 1
            """, nativeQuery = true)
    Optional<Long> findNextCandidateEventId(@Param("now") OffsetDateTime now);

    @Query(value = """
            SELECT event.id
            FROM outbox_events event
            JOIN task_approvals approval ON approval.id = event.approval_id
            JOIN tasks task ON task.id = approval.task_id
            JOIN teams team ON team.id = task.team_id
            JOIN task_ai_evaluations evaluation
                ON evaluation.approval_id = event.approval_id AND evaluation.status = 'PENDING'
            WHERE event.id = :outboxId AND event.status = 'QUEUED'
                AND event.available_at <= :now AND event.attempts < 3
                AND approval.status = 'APPROVED' AND task.status = 'DONE'
                AND NOT EXISTS (
                    SELECT 1 FROM team_deletion_requests deletion_request
                    WHERE deletion_request.team_id = team.id AND NOT deletion_request.cancelled
                        AND deletion_request.target_membership_version = team.membership_version
                )
            FOR UPDATE OF event SKIP LOCKED
            """, nativeQuery = true)
    Optional<Long> findReadyEventIdForUpdate(@Param("outboxId") Long outboxId, @Param("now") OffsetDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE outbox_events
            SET status = 'PROCESSING', attempts = attempts + 1,
                lease_token = :leaseToken, lease_until = :leaseUntil, updated_at = :now
            WHERE id = :outboxId AND attempts < 3
            """, nativeQuery = true)
    int markProcessing(@Param("outboxId") Long outboxId, @Param("leaseToken") UUID leaseToken,
                       @Param("leaseUntil") OffsetDateTime leaseUntil, @Param("now") OffsetDateTime now);

    @Query(value = """
            SELECT evaluation.id AS "evaluationId", approval.task_id AS "taskId", event.attempts,
                evaluation.model, evaluation.supported_extensions AS "supportedExtensions",
                evaluation.max_input_bytes AS "maxInputBytes"
            FROM outbox_events event
            JOIN task_approvals approval ON approval.id = event.approval_id
            JOIN task_ai_evaluations evaluation ON evaluation.approval_id = event.approval_id
            WHERE event.id = :outboxId AND event.lease_token = :leaseToken AND evaluation.status = 'PENDING'
            """, nativeQuery = true)
    Optional<ClaimedEvaluation> findClaimedEvaluation(@Param("outboxId") Long outboxId, @Param("leaseToken") UUID leaseToken);

    @Query(value = """
            SELECT id FROM outbox_events
            WHERE status = 'PROCESSING' AND lease_until <= :now
            ORDER BY id
            LIMIT 20
            """, nativeQuery = true)
    List<Long> findLeaseExpiredEventIds(@Param("now") OffsetDateTime now);

    @Query(value = """
            SELECT id FROM outbox_events
            WHERE id = :outboxId AND status = 'PROCESSING' AND lease_until <= :now
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<Long> findLeaseExpiredEventIdForUpdate(@Param("outboxId") Long outboxId, @Param("now") OffsetDateTime now);

    @Query(value = """
            SELECT approval_id AS "approvalId", attempts FROM outbox_events WHERE id = :outboxId
            """, nativeQuery = true)
    ExecutionState findExecutionState(@Param("outboxId") Long outboxId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select event from AiEvaluationOutboxEvent event
            where event.id = :outboxId
                and event.status = com.fairplay.outbox.entity.AiEvaluationOutboxStatus.PROCESSING
                and event.leaseToken = :leaseToken
            """)
    Optional<AiEvaluationOutboxEvent> findProcessingEventForUpdate(@Param("outboxId") Long outboxId,
                                                                @Param("leaseToken") UUID leaseToken);

    @Query(value = """
            SELECT task.team_id
            FROM outbox_events event
            JOIN task_approvals approval ON approval.id = event.approval_id
            JOIN tasks task ON task.id = approval.task_id
            WHERE event.id = :outboxId
            """, nativeQuery = true)
    Optional<Long> findTeamIdByEventId(@Param("outboxId") Long outboxId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE outbox_events
            SET status = 'QUEUED', available_at = :availableAt,
                lease_token = NULL, lease_until = NULL, updated_at = :now
            WHERE id = :outboxId
            """, nativeQuery = true)
    int scheduleAutomaticRetry(@Param("outboxId") Long outboxId, @Param("availableAt") OffsetDateTime availableAt,
                               @Param("now") OffsetDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE outbox_events
            SET status = 'FINISHED', lease_token = NULL, lease_until = NULL, updated_at = :now
            WHERE id = :outboxId
            """, nativeQuery = true)
    int markFinished(@Param("outboxId") Long outboxId, @Param("now") OffsetDateTime now);
}
