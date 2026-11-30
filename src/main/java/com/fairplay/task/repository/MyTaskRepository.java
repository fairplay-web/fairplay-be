package com.fairplay.task.repository;

import com.fairplay.task.dto.response.MyTaskSummaryResponse;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface MyTaskRepository extends Repository<Task, Long> {
    String CURRENT_TASKS = """
                SELECT task.id, space.id AS "spaceId", space.name AS "spaceName",
                    team.id AS "teamId", team.name AS "teamName", task.title, task.status,
                    task.start_at AS "startAt", task.due_at AS "dueAt",
                    assignment.allocation_percent AS "allocationPercent",
                    EXISTS (SELECT 1 FROM team_deletion_requests request WHERE request.team_id=team.id
                        AND NOT request.cancelled
                        AND request.target_membership_version=team.membership_version) AS frozen,
                    EXISTS (SELECT 1 FROM evaluation_rounds round WHERE round.space_id=space.id
                        AND round.type='FINAL' AND round.opens_at <= :asOf) AS "workClosed",
                    (SELECT COUNT(*) FROM team_memberships member
                        WHERE member.team_id=team.id AND member.status='APPROVED') < 2 AS "tooSmall"
                FROM task_assignments assignment
                JOIN tasks task ON task.id=assignment.task_id
                JOIN teams team ON team.id=task.team_id
                JOIN spaces space ON space.id=team.space_id
                JOIN space_memberships space_member ON space_member.space_id=space.id
                    AND space_member.user_id=assignment.user_id
                JOIN team_memberships team_member ON team_member.team_id=team.id
                    AND team_member.user_id=assignment.user_id AND team_member.status='APPROVED'
                WHERE assignment.user_id=:userId AND task.status IN ('TODO','IN_PROGRESS','REVISING')
                """;

    interface TaskRow {
        Long getId();
        Long getSpaceId();
        String getSpaceName();
        Long getTeamId();
        String getTeamName();
        String getTitle();
        TaskStatus getStatus();
        LocalDateTime getStartAt();
        LocalDateTime getDueAt();
        int getAllocationPercent();
        boolean getFrozen();
        boolean getWorkClosed();
        boolean getTooSmall();
    }

    @Query(value = CURRENT_TASKS + " ORDER BY task.due_at, task.id LIMIT :size OFFSET :offset", nativeQuery = true)
    List<TaskRow> findRows(@Param("userId") UUID userId, @Param("asOf") LocalDateTime asOf,
                          @Param("size") int size, @Param("offset") long offset);

    default List<MyTaskSummaryResponse> find(UUID userId, LocalDateTime asOf, int size, long offset) {
        return findRows(userId, asOf, size, offset).stream().map(row -> summary(row, asOf)).toList();
    }

    static MyTaskSummaryResponse summary(TaskRow row, LocalDateTime asOf) {
        var reasons = new ArrayList<String>();
        if (row.getFrozen()) reasons.add("TEAM_DELETION_IN_PROGRESS");
        if (row.getWorkClosed()) reasons.add("TASK_WORK_CLOSED");
        if (row.getTooSmall()) reasons.add("INSUFFICIENT_TEAM_MEMBERS");
        LocalDateTime dueAt = row.getDueAt();
        return new MyTaskSummaryResponse(row.getId(), row.getSpaceId(),
                row.getSpaceName(), row.getTeamId(), row.getTeamName(),
                row.getTitle(), row.getStatus(), row.getStartAt(), dueAt, dueAt.isBefore(asOf),
                row.getAllocationPercent(), List.copyOf(reasons));
    }
}
