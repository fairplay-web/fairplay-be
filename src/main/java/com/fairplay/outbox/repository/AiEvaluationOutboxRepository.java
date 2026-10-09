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
            UPDATE outbox_events SET status='QUEUED',attempts=0,available_at=:now,
                lease_token=null,lease_until=null,updated_at=:now
            WHERE id=:outboxId AND event_type='TASK_APPROVED' AND status='FINISHED'
            """, nativeQuery = true)
    int requeueForManualRetry(@Param("outboxId") Long outboxId, @Param("now") OffsetDateTime now);

    @Query(value = """
            SELECT o.id FROM outbox_events o
            JOIN task_approvals a ON a.id=o.approval_id JOIN tasks t ON t.id=a.task_id
            JOIN teams team ON team.id=t.team_id
            JOIN task_ai_evaluations evaluation ON evaluation.approval_id=o.approval_id AND evaluation.status='PENDING'
            WHERE o.event_type='TASK_APPROVED' AND o.status='QUEUED' AND o.available_at<=:now
                AND a.status='APPROVED' AND t.status='DONE'
                AND NOT EXISTS(SELECT 1 FROM team_deletion_requests r WHERE r.team_id=team.id
                    AND NOT r.cancelled AND NOT r.invalidated AND r.target_membership_version=team.membership_version)
            ORDER BY o.available_at,o.id LIMIT 1
            """, nativeQuery = true)
    Optional<Long> findReadyId(@Param("now") OffsetDateTime now);

    @Query(value = """
            SELECT o.id FROM outbox_events o JOIN task_approvals a ON a.id=o.approval_id
            JOIN tasks t ON t.id=a.task_id JOIN teams team ON team.id=t.team_id
            JOIN task_ai_evaluations evaluation ON evaluation.approval_id=o.approval_id AND evaluation.status='PENDING'
            WHERE o.id=:outboxId AND o.status='QUEUED' AND o.available_at<=:now AND o.attempts<3
                AND a.status='APPROVED' AND t.status='DONE'
                AND NOT EXISTS(SELECT 1 FROM team_deletion_requests r WHERE r.team_id=team.id
                    AND NOT r.cancelled AND NOT r.invalidated AND r.target_membership_version=team.membership_version)
            FOR UPDATE OF o SKIP LOCKED
            """, nativeQuery = true)
    Optional<Long> findReadyIdForUpdate(@Param("outboxId") Long outboxId, @Param("now") OffsetDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE outbox_events SET status='PROCESSING',attempts=attempts+1,lease_token=:token,lease_until=:leaseUntil,updated_at=:now
            WHERE id=:outboxId AND attempts<3
            """, nativeQuery = true)
    int markProcessing(@Param("outboxId") Long outboxId, @Param("token") UUID token,
                       @Param("leaseUntil") OffsetDateTime leaseUntil, @Param("now") OffsetDateTime now);

    @Query(value = """
            SELECT e.id AS "evaluationId",a.task_id AS "taskId",o.attempts,
                e.model,e.supported_extensions AS "supportedExtensions",e.max_input_bytes AS "maxInputBytes"
            FROM outbox_events o JOIN task_approvals a ON a.id=o.approval_id
            JOIN task_ai_evaluations e ON e.approval_id=o.approval_id
            WHERE o.id=:outboxId AND o.lease_token=:token AND e.status='PENDING'
            """, nativeQuery = true)
    Optional<ClaimedEvaluation> findClaimedEvaluation(@Param("outboxId") Long outboxId, @Param("token") UUID token);

    @Query(value = """
            SELECT id FROM outbox_events WHERE event_type='TASK_APPROVED' AND status='PROCESSING'
                AND lease_until<=:now ORDER BY id LIMIT 20
            """, nativeQuery = true)
    List<Long> findExpiredIds(@Param("now") OffsetDateTime now);

    @Query(value = """
            SELECT id FROM outbox_events WHERE id=:outboxId AND status='PROCESSING' AND lease_until<=:now
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<Long> findExpiredIdForUpdate(@Param("outboxId") Long outboxId, @Param("now") OffsetDateTime now);

    @Query(value = """
            SELECT approval_id AS "approvalId",attempts FROM outbox_events WHERE id=:outboxId
            """, nativeQuery = true)
    ExecutionState findExecutionState(@Param("outboxId") Long outboxId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select event from AiEvaluationOutboxEvent event
            where event.id = :outboxId and event.status = 'PROCESSING' and event.leaseToken = :token
            """)
    Optional<AiEvaluationOutboxEvent> findActiveForUpdate(@Param("outboxId") Long outboxId, @Param("token") UUID token);

    @Query(value = """
            SELECT t.team_id FROM outbox_events o JOIN task_approvals a ON a.id=o.approval_id
            JOIN tasks t ON t.id=a.task_id WHERE o.id=:outboxId
            """, nativeQuery = true)
    Optional<Long> findTeamId(@Param("outboxId") Long outboxId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE outbox_events SET status='QUEUED',available_at=:availableAt,lease_token=null,lease_until=null,updated_at=:now
            WHERE id=:outboxId
            """, nativeQuery = true)
    int scheduleRetry(@Param("outboxId") Long outboxId, @Param("availableAt") OffsetDateTime availableAt,
                      @Param("now") OffsetDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE outbox_events SET status='FINISHED',lease_token=null,lease_until=null,updated_at=:now WHERE id=:outboxId
            """, nativeQuery = true)
    int markFinished(@Param("outboxId") Long outboxId, @Param("now") OffsetDateTime now);
}
