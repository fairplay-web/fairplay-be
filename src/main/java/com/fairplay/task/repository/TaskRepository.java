package com.fairplay.task.repository;

import com.fairplay.task.entity.Task;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskRepository extends JpaRepository<Task, Long> {
    interface MyWorkSummaryTotals {
        BigDecimal getTeamTotalWeight();
        BigDecimal getTeamDoneWeight();
        BigDecimal getMyAssignedWeight();
        BigDecimal getMyDoneWeight();
        int getMyPendingApprovalCount();
        int getMyOverdueTaskCount();
    }

    @Query(value = """
            SELECT COALESCE(SUM(CAST(t.weight AS numeric)), 0) AS "teamTotalWeight",
                COALESCE(SUM(CAST(t.weight AS numeric)) FILTER (WHERE t.status = 'DONE'), 0) AS "teamDoneWeight",
                COALESCE(SUM(CAST(t.weight AS numeric) * a.allocation_percent / 100), 0) AS "myAssignedWeight",
                COALESCE(SUM(CAST(t.weight AS numeric) * a.allocation_percent / 100)
                    FILTER (WHERE t.status = 'DONE'), 0) AS "myDoneWeight",
                COUNT(*) FILTER (WHERE a.id IS NOT NULL AND t.status = 'PENDING_APPROVAL') AS "myPendingApprovalCount",
                COUNT(*) FILTER (WHERE a.id IS NOT NULL AND t.status IN ('TODO', 'IN_PROGRESS')
                    AND t.due_at < :asOf) AS "myOverdueTaskCount"
            FROM tasks t
            LEFT JOIN task_assignments a ON a.task_id = t.id AND a.user_id = :userId
            WHERE t.team_id = :teamId
            """, nativeQuery = true)
    MyWorkSummaryTotals summarizeMyWork(@Param("teamId") Long teamId, @Param("userId") UUID userId,
                                       @Param("asOf") OffsetDateTime asOf);

    @Query("select task.teamId from Task task where task.id = :id")
    Optional<Long> findTeamIdById(@Param("id") Long id);
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE tasks SET version = version + 1, updated_at = :now, last_activity_at = :activity
            WHERE id = :taskId AND version = :expectedVersion
            """, nativeQuery = true)
    int updateContributionVersion(@Param("taskId") Long taskId, @Param("now") OffsetDateTime now,
                                  @Param("activity") OffsetDateTime activity, @Param("expectedVersion") Long expectedVersion);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE tasks SET status = :status, version = version + 1, updated_at = :now, last_activity_at = :now
            WHERE id = :taskId AND version = :expectedVersion
            """, nativeQuery = true)
    int transitionApprovalStatus(@Param("taskId") Long taskId, @Param("status") String status,
                                 @Param("now") OffsetDateTime now, @Param("expectedVersion") Long expectedVersion);

    @Modifying(flushAutomatically = true)
    @Query(value = "UPDATE tasks SET version=version+1, updated_at=:updatedAt, last_activity_at=:lastActivityAt WHERE id=:taskId", nativeQuery = true)
    int updateTaskVersionAndActivityForDeliverableChange(@Param("taskId") Long taskId,
            @Param("updatedAt") OffsetDateTime updatedAt, @Param("lastActivityAt") OffsetDateTime lastActivityAt);

    List<Task> findByTeamIdOrderByCreatedAtDescIdDesc(Long teamId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Task t where t.id = :id")
    Optional<Task> findByIdForUpdate(@Param("id") Long id);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE tasks SET title = :title, description = :description, weight = :weight,
                start_at = :startAt, due_at = :dueAt, status = :status, completion_reviewer_id = :reviewerId,
                updated_at = :now, last_activity_at = :lastActivityAt, version = version + 1
            WHERE id = :id AND version = :expectedVersion
            """, nativeQuery = true)
    int updateTask(@Param("id") Long id, @Param("title") String title, @Param("description") String description,
                   @Param("weight") int weight, @Param("startAt") OffsetDateTime startAt, @Param("dueAt") OffsetDateTime dueAt,
                   @Param("status") String status, @Param("reviewerId") UUID reviewerId,
                   @Param("now") OffsetDateTime now, @Param("lastActivityAt") OffsetDateTime lastActivityAt,
                   @Param("expectedVersion") Long expectedVersion);


}
