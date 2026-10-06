package com.fairplay.ai.service;

import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.client.EvaluationInput;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AiEvaluationExecutionService {
    private final JdbcTemplate jdbc;
    private final AiEvaluationService evaluations;
    private final EvaluationInputService inputs;
    private final TaskRepository tasks;
    private final AiEvaluationProperties properties;
    private final Clock clock;
    private final TeamLifecycleGuard lifecycleGuard;

    public record Execution(Long outboxId, Long evaluationId, Long taskId, Long approvalId, UUID token, int attempt,
                            String inputHash, EvaluationInputService.Policy policy) {}

    @Transactional
    public Execution claim() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<Long> ready = jdbc.queryForList("""
                SELECT o.id FROM outbox_events o
                JOIN task_approvals a ON a.id=o.approval_id JOIN tasks t ON t.id=a.task_id
                JOIN teams team ON team.id=t.team_id
                WHERE o.event_type='TASK_APPROVED' AND o.status='QUEUED' AND o.available_at<=?
                    AND a.status='APPROVED' AND t.status='DONE'
                    AND NOT EXISTS(SELECT 1 FROM team_deletion_requests r WHERE r.team_id=team.id
                        AND NOT r.cancelled AND NOT r.invalidated AND r.target_membership_version=team.membership_version)
                ORDER BY o.available_at,o.id LIMIT 1
                """, Long.class, now);
        if (ready.isEmpty()) return null;
        Long outboxId = ready.get(0);
        if (!lockTeamForOutbox(outboxId)) return null;
        if (jdbc.queryForList("""
                SELECT o.id FROM outbox_events o JOIN task_approvals a ON a.id=o.approval_id
                JOIN tasks t ON t.id=a.task_id JOIN teams team ON team.id=t.team_id
                WHERE o.id=? AND o.status='QUEUED' AND o.available_at<=? AND o.attempts<3
                    AND a.status='APPROVED' AND t.status='DONE'
                    AND NOT EXISTS(SELECT 1 FROM team_deletion_requests r WHERE r.team_id=team.id
                        AND NOT r.cancelled AND NOT r.invalidated AND r.target_membership_version=team.membership_version)
                FOR UPDATE OF o SKIP LOCKED
                """, Long.class, outboxId, now).isEmpty()) return null;
        Long approvalId = jdbc.queryForObject("SELECT approval_id FROM outbox_events WHERE id=?", Long.class, outboxId);
        Long taskId = jdbc.queryForObject("SELECT task_id FROM task_approvals WHERE id=?", Long.class, approvalId);
        // Reservations created before AI activation are hydrated once, without inventing a score.
        if (jdbc.queryForObject("SELECT count(*) FROM task_ai_evaluations WHERE approval_id=?", Long.class, approvalId) == 0) {
            try { evaluations.reserve(approvalId, taskId, now); }
            catch (EvaluationFailure failure) {
                recordLegacyInputFailure(approvalId, taskId, failure.code(), now);
                jdbc.update("UPDATE outbox_events SET status='FINISHED',updated_at=? WHERE id=?", now, outboxId);
                return null;
            }
        }
        UUID token = UUID.randomUUID();
        jdbc.update("""
                UPDATE outbox_events SET status='PROCESSING',attempts=attempts+1,lease_token=?,lease_until=?,updated_at=?
                WHERE id=? AND attempts<3
                """, token, now.plus(properties.leaseDuration()), now, outboxId);
        List<Execution> selected = jdbc.query("""
                SELECT o.id AS outbox_id,o.attempts,e.* FROM outbox_events o
                JOIN task_ai_evaluations e ON e.approval_id=o.approval_id
                WHERE o.id=? AND o.lease_token=? AND e.status='PENDING'
                """, (row, index) -> new Execution(outboxId, row.getLong("id"), taskId, approvalId, token,
                    row.getInt("attempts"), row.getString("input_hash"), new EvaluationInputService.Policy(
                        row.getString("model"), row.getString("prompt_version"), row.getString("rubric_version"),
                        EvaluationInputService.extensions(row.getString("supported_extensions")), row.getLong("max_input_bytes"))),
                outboxId, token);
        if (selected.isEmpty()) {
            jdbc.update("UPDATE outbox_events SET status='FINISHED',lease_token=null,lease_until=null,updated_at=? WHERE id=?", now, outboxId);
            return null;
        }
        Execution execution = selected.get(0);
        jdbc.update("UPDATE task_ai_evaluations SET status='PROCESSING',updated_at=? WHERE id=?", now, execution.evaluationId());
        jdbc.update("""
                INSERT INTO ai_evaluation_attempts(evaluation_id,attempt_number,lease_token,status,created_at)
                VALUES (?,?,?,'PROCESSING',?)
                """, execution.evaluationId(), execution.attempt(), token, now);
        return execution;
    }

    @Transactional(readOnly = true)
    public EvaluationInput loadInput(Execution execution) {
        var task = tasks.findById(execution.taskId()).orElseThrow(() -> new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE));
        if (task.getStatus() != TaskStatus.DONE) throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE);
        var input = inputs.load(task, execution.policy());
        if (!input.hash().equals(execution.inputHash())) throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE);
        return input;
    }

    @Transactional
    public boolean complete(Execution execution, EvaluationResultValidator.ValidatedResult result) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!lockActiveExecution(execution, now)) return false;
        jdbc.update("""
                UPDATE task_ai_evaluations SET status=?,score=?,result_json=CAST(? AS JSONB),failure_code=?,updated_at=?
                WHERE id=? AND status='PROCESSING'
                """, result.status().name(), result.score(), evaluations.json(result),
                result.failureCode() == null ? null : result.failureCode().name(), now, execution.evaluationId());
        jdbc.update("UPDATE ai_evaluation_attempts SET status=?,failure_code=?,finished_at=? WHERE lease_token=?",
                result.status().name(), result.failureCode() == null ? null : result.failureCode().name(), now, execution.token());
        finishOutbox(execution.outboxId(), now);
        return true;
    }

    @Transactional
    public boolean fail(Execution execution, EvaluationFailure failure) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!lockActiveExecution(execution, now)) return false;
        jdbc.update("UPDATE ai_evaluation_attempts SET status='FAILED',failure_code=?,finished_at=? WHERE lease_token=?",
                failure.code().name(), now, execution.token());
        retryOrFinish(execution.outboxId(), execution.evaluationId(), execution.attempt(), failure, now);
        return true;
    }

    @Transactional
    public void recoverExpired() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<Long> expired = jdbc.queryForList("""
                SELECT id FROM outbox_events WHERE event_type='TASK_APPROVED' AND status='PROCESSING'
                    AND lease_until<=? ORDER BY id LIMIT 20
                """, Long.class, now);
        for (Long outboxId : expired) {
            if (!lockTeamForOutbox(outboxId)) continue;
            if (jdbc.queryForList("""
                    SELECT id FROM outbox_events WHERE id=? AND status='PROCESSING' AND lease_until<=?
                    FOR UPDATE SKIP LOCKED
                    """, Long.class, outboxId, now).isEmpty()) continue;
            var row = jdbc.queryForMap("SELECT approval_id,attempts,lease_token FROM outbox_events WHERE id=?", outboxId);
            Long evaluationId = jdbc.queryForObject("SELECT id FROM task_ai_evaluations WHERE approval_id=?",
                    Long.class, row.get("approval_id"));
            jdbc.update("UPDATE ai_evaluation_attempts SET status='EXPIRED',failure_code='UPSTREAM_UNAVAILABLE',finished_at=? WHERE lease_token=?",
                    now, row.get("lease_token"));
            retryOrFinish(outboxId, evaluationId, ((Number) row.get("attempts")).intValue(),
                    new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE), now);
        }
        jdbc.update("DELETE FROM ai_evaluation_attempts WHERE finished_at<?", now.minusDays(90));
    }

    private boolean lockActiveExecution(Execution execution, OffsetDateTime now) {
        if (!lockTeamForOutbox(execution.outboxId())) return false;
        return !jdbc.queryForList("""
                SELECT id FROM outbox_events WHERE id=? AND status='PROCESSING' AND lease_token=? AND lease_until>?
                FOR UPDATE
                """, Long.class, execution.outboxId(), execution.token(), now).isEmpty();
    }
    private boolean lockTeamForOutbox(Long outboxId) {
        List<Long> teamIds = jdbc.queryForList("""
                SELECT t.team_id FROM outbox_events o JOIN task_approvals a ON a.id=o.approval_id
                JOIN tasks t ON t.id=a.task_id WHERE o.id=?
                """, Long.class, outboxId);
        if (teamIds.isEmpty()) return false;
        // Match lifecycle writes: team gate first, then outbox/result rows. Never hold it across the external call.
        lifecycleGuard.work(teamIds.get(0));
        return true;
    }
    private void retryOrFinish(Long outboxId, Long evaluationId, int attempt, EvaluationFailure failure, OffsetDateTime now) {
        if (failure.retryable() && attempt < 3) {
            jdbc.update("UPDATE task_ai_evaluations SET status='PENDING',updated_at=? WHERE id=? AND status='PROCESSING'", now, evaluationId);
            jdbc.update("""
                    UPDATE outbox_events SET status='QUEUED',available_at=?,lease_token=null,lease_until=null,updated_at=? WHERE id=?
                    """, now.plusMinutes(attempt == 1 ? 1 : 5), now, outboxId);
        } else {
            jdbc.update("""
                    UPDATE task_ai_evaluations SET status='NEEDS_REVIEW',score=null,failure_code=?,updated_at=?
                    WHERE id=? AND status='PROCESSING'
                    """, failure.code().name(), now, evaluationId);
            finishOutbox(outboxId, now);
        }
    }
    private void finishOutbox(Long outboxId, OffsetDateTime now) {
        jdbc.update("UPDATE outbox_events SET status='FINISHED',lease_token=null,lease_until=null,updated_at=? WHERE id=?", now, outboxId);
    }
    private void recordLegacyInputFailure(Long approvalId, Long taskId, FailureCode code, OffsetDateTime now) {
        Long spaceId = jdbc.queryForObject("SELECT team.space_id FROM tasks t JOIN teams team ON team.id=t.team_id WHERE t.id=?", Long.class, taskId);
        var policy = inputs.policy(spaceId);
        jdbc.update("""
                INSERT INTO task_ai_evaluations(task_id,approval_id,status,failure_code,input_manifest,model,prompt_version,
                    rubric_version,supported_extensions,max_input_bytes,created_at,updated_at)
                VALUES (?,?,'NEEDS_REVIEW',?,'[]'::jsonb,?,?,?,?,?,?,?) ON CONFLICT(approval_id) DO NOTHING
                """, taskId, approvalId, code.name(), policy.model(), policy.promptVersion(), policy.rubricVersion(),
                String.join(",", policy.extensions().stream().sorted().toList()), policy.maxBytes(), now, now);
    }
}
