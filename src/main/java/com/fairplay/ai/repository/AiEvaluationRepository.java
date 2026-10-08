package com.fairplay.ai.repository;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AiEvaluationRepository {
    private final JdbcTemplate jdbcTemplate;

    public record StoredEvaluation(Long id, Long taskId, Long approvalId, String status, BigDecimal score,
                                   String resultJson, String failureCode, String model,
                                   OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public void insertPending(Long taskId, Long approvalId, String model, Set<String> supportedExtensions,
                              long maxInputBytes, OffsetDateTime now) {
        jdbcTemplate.update("""
                INSERT INTO task_ai_evaluations(task_id,approval_id,status,model,
                    supported_extensions,max_input_bytes,created_at,updated_at)
                VALUES (?,?,'PENDING',?,?,?,?,?) ON CONFLICT(approval_id) DO NOTHING
                """, taskId, approvalId, model,
                String.join(",", supportedExtensions.stream().sorted().toList()), maxInputBytes, now, now);
    }

    public Optional<StoredEvaluation> findByApprovalId(Long approvalId) {
        return jdbcTemplate.query("SELECT * FROM task_ai_evaluations WHERE approval_id=?",
                (row, index) -> new StoredEvaluation(row.getLong("id"), row.getLong("task_id"), row.getLong("approval_id"),
                        row.getString("status"), row.getBigDecimal("score"), row.getString("result_json"),
                        row.getString("failure_code"), row.getString("model"),
                        row.getObject("created_at", OffsetDateTime.class), row.getObject("updated_at", OffsetDateTime.class)),
                approvalId).stream().findFirst();
    }

    public Long findIdByApprovalId(Long approvalId) {
        return jdbcTemplate.queryForObject("SELECT id FROM task_ai_evaluations WHERE approval_id=?", Long.class, approvalId);
    }

    public void markProcessing(Long evaluationId, OffsetDateTime now) {
        jdbcTemplate.update("UPDATE task_ai_evaluations SET status='PROCESSING',updated_at=? WHERE id=?", now, evaluationId);
    }

    public void saveResult(Long evaluationId, String status, BigDecimal score, String resultJson,
                           String failureCode, OffsetDateTime now) {
        jdbcTemplate.update("""
                UPDATE task_ai_evaluations SET status=?,score=?,result_json=CAST(? AS JSONB),failure_code=?,updated_at=?
                WHERE id=? AND status='PROCESSING'
                """, status, score, resultJson, failureCode, now, evaluationId);
    }

    public void markPendingForRetry(Long evaluationId, OffsetDateTime now) {
        jdbcTemplate.update("UPDATE task_ai_evaluations SET status='PENDING',updated_at=? WHERE id=? AND status='PROCESSING'",
                now, evaluationId);
    }

    public void markNeedsReview(Long evaluationId, String failureCode, OffsetDateTime now) {
        jdbcTemplate.update("""
                UPDATE task_ai_evaluations SET status='NEEDS_REVIEW',score=null,failure_code=?,updated_at=?
                WHERE id=? AND status='PROCESSING'
                """, failureCode, now, evaluationId);
    }
}
