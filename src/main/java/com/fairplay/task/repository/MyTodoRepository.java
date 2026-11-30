package com.fairplay.task.repository;

import com.fairplay.evaluation.dto.response.MyPeerEvaluationSummaryResponse;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.task.dto.response.MyTodoResponse;
import com.fairplay.task.dto.response.MyTodoType;
import com.fairplay.task.entity.Task;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface MyTodoRepository extends Repository<Task, Long> {
    String CURRENT_ITEMS = "WITH current_tasks AS (" + MyTaskRepository.CURRENT_TASKS + "), " + """
                current_items AS (
                    SELECT 'TASK' AS "itemType", current_tasks.*,
                        NULL::varchar AS "roundType", NULL::timestamp AS "opensAt"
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
                    WHERE participant.user_id=:userId AND participant.submitted_at IS NULL
                        AND round.status='OPEN' AND round.closes_at>:asOf
                )
                """;

    interface TodoRow extends MyTaskRepository.TaskRow {
        MyTodoType getItemType();
        EvaluationRoundType getRoundType();
        LocalDateTime getOpensAt();
    }

    @Query(value = CURRENT_ITEMS + "SELECT COUNT(*) FROM current_items", nativeQuery = true)
    long count(@Param("userId") UUID userId, @Param("asOf") LocalDateTime asOf);

    @Query(value = CURRENT_ITEMS + """
                SELECT * FROM current_items
                ORDER BY "dueAt", CASE "itemType" WHEN 'TASK' THEN 0 ELSE 1 END, id
                LIMIT :size OFFSET :offset
                """, nativeQuery = true)
    List<TodoRow> findRows(@Param("userId") UUID userId, @Param("asOf") LocalDateTime asOf,
                          @Param("size") int size, @Param("offset") long offset);

    default List<MyTodoResponse> find(UUID userId, LocalDateTime asOf, int size, long offset) {
        return findRows(userId, asOf, size, offset).stream().map(row -> {
            MyTodoType type = row.getItemType();
            Long id = row.getId();
            LocalDateTime dueAt = row.getDueAt();
            var task = type == MyTodoType.TASK ? MyTaskRepository.summary(row, asOf) : null;
            var evaluation = type == MyTodoType.PEER_EVALUATION
                    ? new MyPeerEvaluationSummaryResponse(id, row.getRoundType(), row.getOpensAt(), dueAt)
                    : null;
            return new MyTodoResponse(type, id, row.getSpaceId(), row.getSpaceName(),
                    row.getTeamId(), row.getTeamName(), row.getTitle(),
                    dueAt, dueAt.isBefore(asOf), task, evaluation);
        }).toList();
    }
}
