package com.fairplay.ai.repository;

import com.fairplay.ai.entity.AiEvaluation;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AiEvaluationRepository extends JpaRepository<AiEvaluation, Long> {
    default void insertPending(Long taskId, Long approvalId, String model, Set<String> supportedExtensions,
                               long maxInputBytes, OffsetDateTime now) {
        insertPending(taskId, approvalId, model, String.join(",", supportedExtensions.stream().sorted().toList()), maxInputBytes, now);
    }

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            INSERT INTO task_ai_evaluations(task_id,approval_id,status,model,
                supported_extensions,max_input_bytes,created_at,updated_at)
            VALUES (:taskId,:approvalId,'PENDING',:model,:extensions,:maxBytes,:now,:now)
            ON CONFLICT(approval_id) DO NOTHING
            """, nativeQuery = true)
    int insertPending(@Param("taskId") Long taskId, @Param("approvalId") Long approvalId, @Param("model") String model,
                      @Param("extensions") String supportedExtensions, @Param("maxBytes") long maxInputBytes,
                      @Param("now") OffsetDateTime now);

    Optional<AiEvaluation> findByApprovalId(Long approvalId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE task_ai_evaluations SET status='PENDING',score=null,result_json=null,failure_code=null,updated_at=:now
            WHERE id=:evaluationId AND status='NEEDS_REVIEW'
                AND failure_code IN ('UPSTREAM_UNAVAILABLE','OUTPUT_VALIDATION_FAILED')
            """, nativeQuery = true)
    int resetForManualRetry(@Param("evaluationId") Long evaluationId, @Param("now") OffsetDateTime now);

    @Query("select evaluation.id from AiEvaluation evaluation where evaluation.approvalId = :approvalId")
    Optional<Long> findIdByApprovalId(@Param("approvalId") Long approvalId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE task_ai_evaluations SET status='PROCESSING',updated_at=:now WHERE id=:evaluationId", nativeQuery = true)
    int markProcessing(@Param("evaluationId") Long evaluationId, @Param("now") OffsetDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE task_ai_evaluations SET status=:status,score=:score,result_json=CAST(:resultJson AS JSONB),
                failure_code=:failureCode,updated_at=:now WHERE id=:evaluationId AND status='PROCESSING'
            """, nativeQuery = true)
    int saveResult(@Param("evaluationId") Long evaluationId, @Param("status") String status, @Param("score") BigDecimal score,
                   @Param("resultJson") String resultJson, @Param("failureCode") String failureCode, @Param("now") OffsetDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE task_ai_evaluations SET status='PENDING',updated_at=:now WHERE id=:evaluationId AND status='PROCESSING'
            """, nativeQuery = true)
    int markPendingForRetry(@Param("evaluationId") Long evaluationId, @Param("now") OffsetDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE task_ai_evaluations SET status='NEEDS_REVIEW',score=null,failure_code=:failureCode,updated_at=:now
            WHERE id=:evaluationId AND status='PROCESSING'
            """, nativeQuery = true)
    int markNeedsReview(@Param("evaluationId") Long evaluationId, @Param("failureCode") String failureCode,
                        @Param("now") OffsetDateTime now);
}
