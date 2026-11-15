package com.fairplay.task.repository;

import com.fairplay.task.dto.response.MyTaskSummaryResponse;
import com.fairplay.task.entity.TaskStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class MyTaskRepository {
    private final JdbcTemplate jdbcTemplate;

    static final String CURRENT_TASKS = """
                SELECT task.id, space.id AS space_id, space.name AS space_name,
                    team.id AS team_id, team.name AS team_name, task.title, task.status,
                    task.start_at, task.due_at, assignment.allocation_percent,
                    EXISTS (SELECT 1 FROM team_deletion_requests request WHERE request.team_id=team.id
                        AND NOT request.cancelled
                        AND request.target_membership_version=team.membership_version) AS frozen,
                    EXISTS (SELECT 1 FROM evaluation_rounds round WHERE round.space_id=space.id
                        AND round.type='FINAL' AND round.closes_at <= ?) AS work_closed,
                    (SELECT COUNT(*) FROM team_memberships member
                        WHERE member.team_id=team.id AND member.status='APPROVED') < 2 AS too_small
                FROM task_assignments assignment
                JOIN tasks task ON task.id=assignment.task_id
                JOIN teams team ON team.id=task.team_id
                JOIN spaces space ON space.id=team.space_id
                JOIN space_memberships space_member ON space_member.space_id=space.id
                    AND space_member.user_id=assignment.user_id
                JOIN team_memberships team_member ON team_member.team_id=team.id
                    AND team_member.user_id=assignment.user_id AND team_member.status='APPROVED'
                WHERE assignment.user_id=? AND task.status IN ('TODO','IN_PROGRESS','REVISING')
                """;

    public List<MyTaskSummaryResponse> find(UUID userId, LocalDateTime asOf, int size, long offset) {
        return jdbcTemplate.query(CURRENT_TASKS + " ORDER BY task.due_at, task.id LIMIT ? OFFSET ?",
                (row, index) -> summary(row, asOf), asOf, userId, size, offset);
    }

    static MyTaskSummaryResponse summary(ResultSet row, LocalDateTime asOf) throws SQLException {
        var reasons = new ArrayList<String>();
        if (row.getBoolean("frozen")) reasons.add("TEAM_DELETION_IN_PROGRESS");
        if (row.getBoolean("work_closed")) reasons.add("TASK_WORK_CLOSED");
        if (row.getBoolean("too_small")) reasons.add("INSUFFICIENT_TEAM_MEMBERS");
        LocalDateTime dueAt = row.getObject("due_at", LocalDateTime.class);
        return new MyTaskSummaryResponse(row.getLong("id"), row.getLong("space_id"),
                row.getString("space_name"), row.getLong("team_id"), row.getString("team_name"),
                row.getString("title"), TaskStatus.valueOf(row.getString("status")),
                row.getObject("start_at", LocalDateTime.class), dueAt, dueAt.isBefore(asOf),
                row.getInt("allocation_percent"), List.copyOf(reasons));
    }
}
