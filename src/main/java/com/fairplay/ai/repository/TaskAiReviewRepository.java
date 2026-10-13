package com.fairplay.ai.repository;

import com.fairplay.ai.dto.AiReviewResponse.Status;
import com.fairplay.ai.entity.TaskAiReview;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskAiReviewRepository extends JpaRepository<TaskAiReview, Long> {
    Optional<TaskAiReview> findByTaskId(Long taskId);
    @Query("select review.id from TaskAiReview review where review.status = :status order by review.createdAt, review.id")
    List<Long> findIdsByStatus(@Param("status") Status status, Pageable pageable);
    @Query("select review.id from TaskAiReview review where review.status in :statuses and review.createdAt <= :cutoff order by review.id")
    List<Long> findExpiredIds(@Param("statuses") List<Status> statuses, @Param("cutoff") OffsetDateTime cutoff, Pageable pageable);
    @Query("select review.taskId from TaskAiReview review where review.id = :id")
    Optional<Long> findTaskIdById(@Param("id") Long id);
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update TaskAiReview review set review.current = false, review.updatedAt = :now where review.taskId = :taskId and review.current = true")
    int invalidateCurrentInput(@Param("taskId") Long taskId, @Param("now") OffsetDateTime now);
}
