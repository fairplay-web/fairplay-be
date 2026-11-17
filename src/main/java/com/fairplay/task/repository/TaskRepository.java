package com.fairplay.task.repository;

import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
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
        int getMyOverdueTaskCount();
    }

    @Query(value = """
            SELECT COALESCE(SUM(CAST(t.weight AS numeric)), 0) AS "teamTotalWeight",
                COALESCE(SUM(CAST(t.weight AS numeric)) FILTER (WHERE t.status = 'DONE'), 0) AS "teamDoneWeight",
                COALESCE(SUM(CAST(t.weight AS numeric) * a.allocation_percent / 100), 0) AS "myAssignedWeight",
                COALESCE(SUM(CAST(t.weight AS numeric) * a.allocation_percent / 100)
                    FILTER (WHERE t.status = 'DONE'), 0) AS "myDoneWeight",
                COUNT(*) FILTER (WHERE a.id IS NOT NULL AND t.status IN ('TODO', 'IN_PROGRESS', 'REVISING')
                    AND t.due_at < :asOf) AS "myOverdueTaskCount"
            FROM tasks t
            LEFT JOIN task_assignments a ON a.task_id = t.id AND a.user_id = :userId
            WHERE t.team_id = :teamId
            """, nativeQuery = true)
    MyWorkSummaryTotals summarizeMyWork(@Param("teamId") Long teamId, @Param("userId") UUID userId,
                                       @Param("asOf") LocalDateTime asOf);

    // 배분율의 공통 분모100은 순서에 영향을 주지 않아 정수 합계로 비교한다.
    @Query(value = """
            SELECT membership.user_id
            FROM team_memberships membership
            JOIN users member ON member.id = membership.user_id
            LEFT JOIN (
                SELECT assignment.user_id, SUM(CAST(task.weight AS numeric) * assignment.allocation_percent) AS assigned_units
                FROM tasks task JOIN task_assignments assignment ON assignment.task_id = task.id
                WHERE task.team_id = :teamId
                GROUP BY assignment.user_id
            ) workload ON workload.user_id = membership.user_id
            WHERE membership.team_id = :teamId AND membership.status = 'APPROVED'
            ORDER BY COALESCE(workload.assigned_units, 0), member.name COLLATE "C", membership.user_id
            LIMIT :count
            """, nativeQuery = true)
    List<UUID> findLeastAssignedMemberIds(@Param("teamId") Long teamId, @Param("count") int count);

    @Query("select task.teamId from Task task where task.id = :id")
    Optional<Long> findTeamIdById(@Param("id") Long id);
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE tasks SET version = version + 1, updated_at = :now, last_activity_at = :activity
            WHERE id = :taskId AND version = :expectedVersion
            """, nativeQuery = true)
    int updateContributionVersion(@Param("taskId") Long taskId, @Param("now") LocalDateTime now,
                                  @Param("activity") LocalDateTime activity, @Param("expectedVersion") Long expectedVersion);

    @Modifying(flushAutomatically = true)
    @Query(value = "UPDATE tasks SET version=version+1, updated_at=:updatedAt, last_activity_at=:lastActivityAt WHERE id=:taskId", nativeQuery = true)
    int updateTaskVersionAndActivity(@Param("taskId") Long taskId,
            @Param("updatedAt") LocalDateTime updatedAt, @Param("lastActivityAt") LocalDateTime lastActivityAt);

    List<Task> findByTeamIdOrderByCreatedAtDescIdDesc(Long teamId);

    int countByTeamId(Long teamId);

    @Query("""
            select task from Task task where task.teamId = :teamId and exists (
                select assignment.id from TaskAssignment assignment
                where assignment.taskId = task.id and assignment.userId = :userId)
            order by task.id
            """)
    List<Task> findAssignedInTeam(@Param("teamId") Long teamId, @Param("userId") UUID userId);

    interface AssignedTaskForHandoff {
        Long getId();
        String getTitle();
        TaskStatus getStatus();
        LocalDateTime getDueAt();
        int getAllocationPercent();
        Long getVersion();
    }

    @Query("""
            select task.id as id, task.title as title, task.status as status, task.dueAt as dueAt,
                   assignment.allocationPercent as allocationPercent, task.version as version
            from Task task join TaskAssignment assignment on assignment.taskId = task.id
            where task.teamId = :teamId and assignment.userId = :userId
            order by task.id
            """)
    List<AssignedTaskForHandoff> findAssignedForHandoff(@Param("teamId") Long teamId, @Param("userId") UUID userId);

    interface MemberOpenTaskCount {
        UUID getUserId();
        long getOpenTaskCount();
    }

    @Query("""
            select assignment.userId as userId, count(task.id) as openTaskCount
            from Task task join TaskAssignment assignment on assignment.taskId = task.id
            where task.teamId = :teamId and task.status <> com.fairplay.task.entity.TaskStatus.DONE
            group by assignment.userId
            """)
    List<MemberOpenTaskCount> countOpenTasksByAssignee(@Param("teamId") Long teamId);

    @Query("""
            select task from Task task
            where task.teamId = :teamId and task.status = com.fairplay.task.entity.TaskStatus.DONE
                and (task.completedAt < :cutoffAt or (:includeCutoff = true and task.completedAt = :cutoffAt))
            order by task.id
            """)
    List<Task> findCompletedForReport(@Param("teamId") Long teamId, @Param("cutoffAt") LocalDateTime cutoffAt,
                                      @Param("includeCutoff") boolean includeCutoff);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Task t where t.id = :id")
    Optional<Task> findByIdForUpdate(@Param("id") Long id);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE tasks SET title = :title, description = :description, weight = :weight,
                start_at = :startAt, due_at = :dueAt, status = :status, completed_at = :completedAt,
                updated_at = :now, last_activity_at = :lastActivityAt, version = version + 1,
                delay_reason = :delayReason, delay_reason_author_id = :delayReasonAuthorId,
                delay_reason_updated_at = :delayReasonUpdatedAt
            WHERE id = :id AND version = :expectedVersion
            """, nativeQuery = true)
    int updateTask(@Param("id") Long id, @Param("title") String title, @Param("description") String description,
                   @Param("weight") int weight, @Param("startAt") LocalDateTime startAt, @Param("dueAt") LocalDateTime dueAt,
                   @Param("status") String status, @Param("completedAt") LocalDateTime completedAt,
                   @Param("now") LocalDateTime now, @Param("lastActivityAt") LocalDateTime lastActivityAt,
                   @Param("expectedVersion") Long expectedVersion,
                   @Param("delayReason") String delayReason, @Param("delayReasonAuthorId") UUID delayReasonAuthorId,
                   @Param("delayReasonUpdatedAt") LocalDateTime delayReasonUpdatedAt);


}
