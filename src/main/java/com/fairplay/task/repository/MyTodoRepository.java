package com.fairplay.task.repository;

import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.task.dto.response.MyTodoType;
import com.fairplay.task.repository.MyTaskRepository.TaskRow;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class MyTodoRepository {
    private final JdbcTemplate jdbcTemplate;

    private static final String CURRENT_ITEMS = "WITH current_tasks AS (" + MyTaskRepository.CURRENT_TASKS + "), " + """
                current_items AS (
                    SELECT 'TASK' AS item_type, current_tasks.*,
                        NULL::varchar AS round_type, NULL::timestamp AS opens_at
                    FROM current_tasks
                    UNION ALL
                    SELECT 'PEER_EVALUATION', round.id, space.id, space.name, team.id, team.name,
                        CASE WHEN round.type='MID' THEN '중간 동료 평가' ELSE '최종 동료 평가' END,
                        NULL::varchar, NULL::timestamp, round.closes_at, NULL::integer,
                        false, false, false, round.type, round.opens_at
                    FROM evaluation_round_participants participant
                    JOIN evaluation_rounds round ON round.id=participant.round_id
                    JOIN spaces space ON space.id=round.space_id
                    JOIN teams team ON team.id=participant.team_id AND team.space_id=space.id
                    JOIN space_memberships member ON member.space_id=space.id
                        AND member.user_id=participant.user_id
                    WHERE participant.user_id=? AND participant.submitted_at IS NULL
                        AND round.status='OPEN' AND round.closes_at>?
                )
                """;

    public record TodoRow(MyTodoType type, Long id, Long spaceId, String spaceName, Long teamId,
            String teamName, String title, LocalDateTime dueAt, TaskRow task,
            EvaluationRoundType roundType, LocalDateTime opensAt) {}

    public long count(UUID userId, LocalDateTime asOf) {
        return jdbcTemplate.queryForObject(CURRENT_ITEMS + "SELECT COUNT(*) FROM current_items", Long.class,
                asOf, userId, userId, asOf);
    }

    public List<TodoRow> findRows(UUID userId, LocalDateTime asOf, int size, long offset) {
        return jdbcTemplate.query(CURRENT_ITEMS + """
                SELECT * FROM current_items
                ORDER BY due_at, CASE item_type WHEN 'TASK' THEN 0 ELSE 1 END, id
                LIMIT ? OFFSET ?
                """, (row, index) -> {
                    MyTodoType type = MyTodoType.valueOf(row.getString("item_type"));
                    TaskRow task = type == MyTodoType.TASK ? TaskRow.from(row) : null;
                    EvaluationRoundType roundType = type == MyTodoType.PEER_EVALUATION
                            ? EvaluationRoundType.valueOf(row.getString("round_type")) : null;
                    return new TodoRow(type, row.getLong("id"), row.getLong("space_id"), row.getString("space_name"),
                            row.getLong("team_id"), row.getString("team_name"), row.getString("title"),
                            row.getObject("due_at", LocalDateTime.class), task, roundType,
                            row.getObject("opens_at", LocalDateTime.class));
                }, asOf, userId, userId, asOf, size, offset);
    }
}
