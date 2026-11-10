package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantWorkResponse.Assignee;
import com.fairplay.assistant.AssistantWorkResponse.Filter;
import com.fairplay.assistant.AssistantWorkResponse.Item;
import com.fairplay.task.entity.TaskStatus;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AssistantWorkRepository {
    private final NamedParameterJdbcTemplate jdbc;

    private static final String OVERDUE = "task.due_at < :asOf";
    private static final String DUE_SOON = "task.due_at >= :asOf AND task.due_at <= :until";

    private static final String INCOMPLETE_TASKS = """
            FROM tasks task JOIN teams team ON team.id=task.team_id
            WHERE team.space_id=:spaceId AND task.status IN ('TODO','IN_PROGRESS','REVISING')
              AND (CAST(:teamId AS bigint) IS NULL OR task.team_id=:teamId)
              AND (CAST(:assigneeId AS uuid) IS NULL OR EXISTS (
                  SELECT 1 FROM task_assignments assignment
                  JOIN team_memberships membership ON membership.team_id=task.team_id
                      AND membership.user_id=assignment.user_id AND membership.status='APPROVED'
                  WHERE assignment.task_id=task.id AND assignment.user_id=:assigneeId))
            """;

    public AssistantWorkResponse listTasks(AssistantContext context, Filter filter, UUID assigneeId,
                                           LocalDateTime asOf, int page, int size) {
        var parameters = taskParameters(context, assigneeId, asOf);
        String matchingTasks = INCOMPLETE_TASKS + deadlinePredicate(filter);
        long totalCount = jdbc.queryForObject("SELECT COUNT(*) " + matchingTasks, parameters, Long.class);
        var taskRows = jdbc.query("""
                SELECT task.id, task.team_id, task.title, task.status, task.due_at, team.name AS team_name,
                  EXISTS(SELECT 1 FROM evaluation_rounds round WHERE round.space_id=team.space_id
                      AND round.type='FINAL' AND round.closes_at<=:asOf) AS closed,
                  (SELECT COUNT(*) FROM team_memberships member WHERE member.team_id=team.id
                      AND member.status='APPROVED')<2 AS too_small,
                  EXISTS(SELECT 1 FROM team_deletion_requests request WHERE request.team_id=team.id
                      AND NOT request.cancelled AND request.target_membership_version=team.membership_version) AS frozen
                """ + matchingTasks + " ORDER BY task.due_at, task.id LIMIT :size OFFSET :offset",
                parameters.addValue("size", size).addValue("offset", (long) page * size), this::readTaskRow);
        var assigneesByTask = findAssignees(taskRows.stream().map(TaskRow::taskId).toList());
        var items = taskRows.stream()
                .map(task -> task.withAssignees(assigneesByTask.getOrDefault(task.taskId(), List.of())))
                .toList();
        return new AssistantWorkResponse(asOf, context.view(), context.scope(), context.teamId(), totalCount, items);
    }

    DeadlineCounts countDeadlines(AssistantContext context, LocalDateTime asOf) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FILTER (WHERE %s) AS overdue_tasks,
                       COUNT(*) FILTER (WHERE %s) AS due_soon_tasks,
                       COUNT(DISTINCT task.team_id) FILTER (WHERE %s) AS overdue_teams
                """.formatted(OVERDUE, DUE_SOON, OVERDUE) + INCOMPLETE_TASKS,
                taskParameters(context, null, asOf), (row, rowNumber) -> new DeadlineCounts(
                        row.getLong("overdue_tasks"), row.getLong("due_soon_tasks"), row.getLong("overdue_teams")));
    }

    record DeadlineCounts(long overdueTasks, long dueSoonTasks, long overdueTeams) {}

    public List<MemberWorkload> findMemberWorkloads(long teamId) {
        return jdbc.query("""
                SELECT member.user_id, person.name,
                  COALESCE(SUM(task.weight * assignment.allocation_percent / 100.0),0) AS workload,
                  COUNT(task.id) AS task_count
                FROM team_memberships member JOIN users person ON person.id=member.user_id
                LEFT JOIN task_assignments assignment ON assignment.user_id=member.user_id
                    AND assignment.task_id IN (SELECT id FROM tasks WHERE team_id=:teamId AND status<>'DONE')
                LEFT JOIN tasks task ON task.id=assignment.task_id
                WHERE member.team_id=:teamId AND member.status='APPROVED'
                GROUP BY member.user_id, person.name ORDER BY workload DESC, member.user_id
                """, Map.of("teamId", teamId), (row, index) -> new MemberWorkload(row.getObject("user_id", UUID.class),
                row.getString("name"), row.getBigDecimal("workload"), row.getLong("task_count")));
    }

    private String deadlinePredicate(Filter filter) {
        return switch (filter) {
            case OVERDUE -> " AND " + OVERDUE;
            case DUE_SOON -> " AND " + DUE_SOON;
            case INCOMPLETE -> "";
        };
    }

    private MapSqlParameterSource taskParameters(AssistantContext context, UUID assigneeId, LocalDateTime asOf) {
        return new MapSqlParameterSource().addValue("spaceId", context.spaceId())
                .addValue("teamId", context.teamId(), Types.BIGINT)
                .addValue("assigneeId", context.scope() == Scope.MY ? context.userId() : assigneeId, Types.OTHER)
                .addValue("asOf", asOf).addValue("until", asOf.plusHours(24));
    }

    private Map<Long, List<Assignee>> findAssignees(List<Long> taskIds) {
        if (taskIds.isEmpty()) return Map.of();
        Map<Long, List<Assignee>> assigneesByTask = new HashMap<>();
        jdbc.query("""
                SELECT assignment.task_id, assignment.user_id, person.name, assignment.allocation_percent
                FROM task_assignments assignment JOIN users person ON person.id=assignment.user_id
                WHERE assignment.task_id IN (:ids) ORDER BY assignment.user_id
                """, Map.of("ids", taskIds), row -> {
                    assigneesByTask.computeIfAbsent(row.getLong("task_id"), key -> new ArrayList<>())
                            .add(new Assignee(row.getObject("user_id", UUID.class), row.getString("name"), row.getInt("allocation_percent")));
                });
        return assigneesByTask;
    }

    private TaskRow readTaskRow(ResultSet row, int rowNumber) throws SQLException {
        var reasons = new ArrayList<String>();
        if (row.getBoolean("closed")) reasons.add("TASK_WORK_CLOSED");
        if (row.getBoolean("too_small")) reasons.add("INSUFFICIENT_TEAM_MEMBERS");
        if (row.getBoolean("frozen")) reasons.add("TEAM_DELETION_IN_PROGRESS");
        return new TaskRow(row.getLong("id"), row.getLong("team_id"), row.getString("team_name"), row.getString("title"),
                TaskStatus.valueOf(row.getString("status")), row.getObject("due_at", LocalDateTime.class), List.copyOf(reasons));
    }

    record MemberWorkload(UUID userId, String name, BigDecimal remainingWorkload, long incompleteTaskCount) {}

    private record TaskRow(long taskId, long teamId, String teamName, String title, TaskStatus status,
                           LocalDateTime dueAt, List<String> workRestrictionReasons) {
        Item withAssignees(List<Assignee> assignees) {
            return new Item(taskId, teamId, teamName, title, status, assignees, dueAt, workRestrictionReasons);
        }
    }
}
