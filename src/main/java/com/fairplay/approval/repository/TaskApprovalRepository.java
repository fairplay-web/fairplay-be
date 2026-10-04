package com.fairplay.approval.repository;

import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.entity.TaskApproval;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskApprovalRepository extends JpaRepository<TaskApproval, Long> {
    @Query("select approval.taskId from TaskApproval approval where approval.id = :approvalId")
    Optional<Long> findTaskIdById(@Param("approvalId") Long approvalId);

    @Query("""
            select approval from TaskApproval approval, Task task
            where approval.taskId = task.id and task.teamId = :teamId
              and approval.reviewerId = :reviewerId and approval.requesterId <> :reviewerId
              and approval.status = :status
            order by approval.requestedAt desc, approval.id desc
            """)
    List<TaskApproval> findReviewRequests(@Param("teamId") Long teamId, @Param("reviewerId") UUID reviewerId,
                                         @Param("status") ApprovalStatus status);

    List<TaskApproval> findByTaskIdOrderByRequestedAtDescIdDesc(Long taskId);

    Optional<TaskApproval> findFirstByTaskIdOrderByRequestedAtDescIdDesc(Long taskId);

    boolean existsByTaskId(Long taskId);

    boolean existsByTaskIdAndStatus(Long taskId, ApprovalStatus status);
}
