package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.assistant.AssistantWorkResponse.Assignee;
import com.fairplay.assistant.AssistantWorkResponse.Filter;
import com.fairplay.assistant.AssistantWorkResponse.Item;
import com.fairplay.assistant.AssistantWorkResponse.Member;
import com.fairplay.task.entity.TaskStatus;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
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

    private static final String CURRENT_WORK = """
            FROM tasks task JOIN teams team ON team.id=task.team_id
            WHERE team.space_id=:spaceId AND task.status IN ('TODO','IN_PROGRESS','REVISING')
              AND (CAST(:teamId AS bigint) IS NULL OR task.team_id=:teamId)
              AND (CAST(:assigneeId AS uuid) IS NULL OR EXISTS (
                  SELECT 1 FROM task_assignments assignment
                  JOIN team_memberships membership ON membership.team_id=task.team_id
                      AND membership.user_id=assignment.user_id AND membership.status='APPROVED'
                  WHERE assignment.task_id=task.id AND assignment.user_id=:assigneeId))
            """;

    public AssistantWorkResponse list(AssistantContext context, Filter filter, UUID assigneeId,
                                      LocalDateTime asOf, int page, int size) {
        if (context.view() == View.MEMBER && context.teamId() == null) {
            return new AssistantWorkResponse(asOf, context.view(), context.scope(), null, 0, List.of());
        }
        var parameters = parameters(context, asOf).addValue("assigneeId",
                context.scope() == Scope.MY ? context.userId() : assigneeId, java.sql.Types.OTHER);
        String predicate = switch (filter) {
            case OVERDUE -> " AND task.due_at < :asOf";
            case DUE_SOON -> " AND task.due_at >= :asOf AND task.due_at <= :until";
            case INCOMPLETE -> "";
        };
        long total = jdbc.queryForObject("SELECT COUNT(*) " + CURRENT_WORK + predicate, parameters, Long.class);
        var rows = jdbc.query("""
                SELECT task.*, team.name AS team_name,
                  EXISTS(SELECT 1 FROM evaluation_rounds round WHERE round.space_id=team.space_id
                      AND round.type='FINAL' AND round.closes_at<=:asOf) AS closed,
                  (SELECT COUNT(*) FROM team_memberships member WHERE member.team_id=team.id
                      AND member.status='APPROVED')<2 AS too_small,
                  EXISTS(SELECT 1 FROM team_deletion_requests request WHERE request.team_id=team.id
                      AND NOT request.cancelled AND request.target_membership_version=team.membership_version) AS frozen
                """ + CURRENT_WORK + predicate + " ORDER BY task.due_at, task.id LIMIT :size OFFSET :offset",
                parameters.addValue("size", size).addValue("offset", (long) page * size), this::task);
        Map<Long, List<Assignee>> assignments = assignments(rows.stream().map(Item::taskId).toList());
        var items = rows.stream().map(item -> new Item(item.taskId(), item.teamId(), item.teamName(), item.title(),
                item.status(), assignments.getOrDefault(item.taskId(), List.of()), item.dueAt(), item.workRestrictionReasons())).toList();
        return new AssistantWorkResponse(asOf, context.view(), context.scope(), context.teamId(), total, items);
    }

    public long count(AssistantContext context, Filter filter, LocalDateTime asOf) {
        if (context.view() == View.MEMBER && context.teamId() == null) return 0;
        String predicate = filter == Filter.OVERDUE ? " AND task.due_at<:asOf"
                : " AND task.due_at>=:asOf AND task.due_at<=:until";
        return jdbc.queryForObject("SELECT COUNT(*) " + CURRENT_WORK + predicate,
                parameters(context, asOf).addValue("assigneeId", context.scope() == Scope.MY ? context.userId() : null,
                        java.sql.Types.OTHER), Long.class);
    }

    public long overdueTeams(AssistantContext context, LocalDateTime asOf) {
        return jdbc.queryForObject("SELECT COUNT(DISTINCT task.team_id) " + CURRENT_WORK + " AND task.due_at<:asOf",
                parameters(context, asOf).addValue("assigneeId", null, java.sql.Types.OTHER), Long.class);
    }

    public List<Member> workloads(long teamId) {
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
                """, Map.of("teamId", teamId), (row, index) -> new Member(row.getObject("user_id", UUID.class),
                row.getString("name"), row.getBigDecimal("workload"), null, row.getLong("task_count")));
    }

    private MapSqlParameterSource parameters(AssistantContext context, LocalDateTime asOf) {
        return new MapSqlParameterSource().addValue("spaceId", context.spaceId())
                .addValue("teamId", context.teamId(), java.sql.Types.BIGINT)
                .addValue("asOf", asOf).addValue("until", asOf.plusHours(24));
    }

    private Map<Long, List<Assignee>> assignments(List<Long> ids) {
        Map<Long, List<Assignee>> result = new HashMap<>();
        if (ids.isEmpty()) return result;
        jdbc.query("""
                SELECT assignment.task_id, assignment.user_id, person.name, assignment.allocation_percent
                FROM task_assignments assignment JOIN users person ON person.id=assignment.user_id
                WHERE assignment.task_id IN (:ids) ORDER BY assignment.user_id
                """, Map.of("ids", ids), row -> {
                    result.computeIfAbsent(row.getLong("task_id"), key -> new ArrayList<>())
                            .add(new Assignee(row.getObject("user_id", UUID.class), row.getString("name"), row.getInt("allocation_percent")));
                });
        return result;
    }

    private Item task(ResultSet row, int index) throws SQLException {
        var reasons = new ArrayList<String>();
        if (row.getBoolean("closed")) reasons.add("TASK_WORK_CLOSED");
        if (row.getBoolean("too_small")) reasons.add("INSUFFICIENT_TEAM_MEMBERS");
        if (row.getBoolean("frozen")) reasons.add("TEAM_DELETION_IN_PROGRESS");
        return new Item(row.getLong("id"), row.getLong("team_id"), row.getString("team_name"), row.getString("title"),
                TaskStatus.valueOf(row.getString("status")), List.of(), row.getObject("due_at", LocalDateTime.class), List.copyOf(reasons));
    }
}
