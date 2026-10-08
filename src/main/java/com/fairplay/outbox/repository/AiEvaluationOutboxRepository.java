package com.fairplay.outbox.repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AiEvaluationOutboxRepository {
    private final JdbcTemplate jdbcTemplate;

    public record ClaimedEvaluation(Long evaluationId, Long taskId, Long approvalId, int attempts,
                                    String model, String supportedExtensions, long maxInputBytes) {}
    public record ExecutionState(Long approvalId, int attempts) {}

    public void insertApprovedTask(Long approvalId, OffsetDateTime now) {
        jdbcTemplate.update("""
                INSERT INTO outbox_events (approval_id, event_type, created_at, updated_at, available_at)
                VALUES (?, 'TASK_APPROVED', ?, ?, ?)
                """, approvalId, now, now, now);
    }

    public Optional<Long> findReadyId(OffsetDateTime now) {
        return jdbcTemplate.queryForList("""
                SELECT o.id FROM outbox_events o
                JOIN task_approvals a ON a.id=o.approval_id JOIN tasks t ON t.id=a.task_id
                JOIN teams team ON team.id=t.team_id
                JOIN task_ai_evaluations evaluation ON evaluation.approval_id=o.approval_id AND evaluation.status='PENDING'
                WHERE o.event_type='TASK_APPROVED' AND o.status='QUEUED' AND o.available_at<=?
                    AND a.status='APPROVED' AND t.status='DONE'
                    AND NOT EXISTS(SELECT 1 FROM team_deletion_requests r WHERE r.team_id=team.id
                        AND NOT r.cancelled AND NOT r.invalidated AND r.target_membership_version=team.membership_version)
                ORDER BY o.available_at,o.id LIMIT 1
                """, Long.class, now).stream().findFirst();
    }

    public boolean lockReady(Long outboxId, OffsetDateTime now) {
        return !jdbcTemplate.queryForList("""
                SELECT o.id FROM outbox_events o JOIN task_approvals a ON a.id=o.approval_id
                JOIN tasks t ON t.id=a.task_id JOIN teams team ON team.id=t.team_id
                JOIN task_ai_evaluations evaluation ON evaluation.approval_id=o.approval_id AND evaluation.status='PENDING'
                WHERE o.id=? AND o.status='QUEUED' AND o.available_at<=? AND o.attempts<3
                    AND a.status='APPROVED' AND t.status='DONE'
                    AND NOT EXISTS(SELECT 1 FROM team_deletion_requests r WHERE r.team_id=team.id
                        AND NOT r.cancelled AND NOT r.invalidated AND r.target_membership_version=team.membership_version)
                FOR UPDATE OF o SKIP LOCKED
                """, Long.class, outboxId, now).isEmpty();
    }

    public void markProcessing(Long outboxId, UUID token, OffsetDateTime leaseUntil, OffsetDateTime now) {
        jdbcTemplate.update("""
                UPDATE outbox_events SET status='PROCESSING',attempts=attempts+1,lease_token=?,lease_until=?,updated_at=?
                WHERE id=? AND attempts<3
                """, token, leaseUntil, now, outboxId);
    }

    public Optional<ClaimedEvaluation> findClaimedEvaluation(Long outboxId, UUID token) {
        return jdbcTemplate.query("""
                SELECT e.id AS evaluation_id,a.task_id,o.approval_id,o.attempts,
                    e.model,e.supported_extensions,e.max_input_bytes FROM outbox_events o
                JOIN task_approvals a ON a.id=o.approval_id
                JOIN task_ai_evaluations e ON e.approval_id=o.approval_id
                WHERE o.id=? AND o.lease_token=? AND e.status='PENDING'
                """, (row, index) -> new ClaimedEvaluation(row.getLong("evaluation_id"), row.getLong("task_id"),
                        row.getLong("approval_id"), row.getInt("attempts"), row.getString("model"),
                        row.getString("supported_extensions"), row.getLong("max_input_bytes")),
                outboxId, token).stream().findFirst();
    }

    public List<Long> findExpiredIds(OffsetDateTime now) {
        return jdbcTemplate.queryForList("""
                SELECT id FROM outbox_events WHERE event_type='TASK_APPROVED' AND status='PROCESSING'
                    AND lease_until<=? ORDER BY id LIMIT 20
                """, Long.class, now);
    }

    public boolean lockExpired(Long outboxId, OffsetDateTime now) {
        return !jdbcTemplate.queryForList("""
                SELECT id FROM outbox_events WHERE id=? AND status='PROCESSING' AND lease_until<=?
                FOR UPDATE SKIP LOCKED
                """, Long.class, outboxId, now).isEmpty();
    }

    public ExecutionState findExecutionState(Long outboxId) {
        return jdbcTemplate.queryForObject("SELECT approval_id,attempts FROM outbox_events WHERE id=?",
                (row, index) -> new ExecutionState(row.getLong("approval_id"), row.getInt("attempts")), outboxId);
    }

    public boolean lockActiveExecution(Long outboxId, UUID token, OffsetDateTime now) {
        return !jdbcTemplate.queryForList("""
                SELECT id FROM outbox_events WHERE id=? AND status='PROCESSING' AND lease_token=? AND lease_until>?
                FOR UPDATE
                """, Long.class, outboxId, token, now).isEmpty();
    }

    public Optional<Long> findTeamId(Long outboxId) {
        return jdbcTemplate.queryForList("""
                SELECT t.team_id FROM outbox_events o JOIN task_approvals a ON a.id=o.approval_id
                JOIN tasks t ON t.id=a.task_id WHERE o.id=?
                """, Long.class, outboxId).stream().findFirst();
    }

    public void scheduleRetry(Long outboxId, OffsetDateTime availableAt, OffsetDateTime now) {
        jdbcTemplate.update("""
                UPDATE outbox_events SET status='QUEUED',available_at=?,lease_token=null,lease_until=null,updated_at=? WHERE id=?
                """, availableAt, now, outboxId);
    }

    public void markFinished(Long outboxId, OffsetDateTime now) {
        jdbcTemplate.update("UPDATE outbox_events SET status='FINISHED',lease_token=null,lease_until=null,updated_at=? WHERE id=?",
                now, outboxId);
    }
}
