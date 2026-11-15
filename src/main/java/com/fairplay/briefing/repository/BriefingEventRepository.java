package com.fairplay.briefing.repository;

import com.fairplay.briefing.dto.BriefingEventType;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
@RequiredArgsConstructor
public class BriefingEventRepository {
    private static final long PUBLICATION_LOCK = 684711209L;
    private static final int PUBLICATION_BATCH_SIZE = 500;
    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;

    public void insert(
            UUID actorId,
            long teamId,
            String targetType,
            long targetId,
            String title,
            BriefingEventType eventType,
            Long commentId,
            LocalDateTime occurredAt,
            Map<String, ?> eventData) {
        jdbcTemplate.update(
                """
                INSERT INTO team_briefing_events(team_id,actor_id,target_type,target_id,title,
                    event_type,comment_id,occurred_at,event_data)
                VALUES (?,?,?,?,?,?,?,?,CAST(? AS jsonb))
                """,
                teamId,
                actorId,
                targetType,
                targetId,
                title,
                eventType.name(),
                commentId,
                occurredAt,
                jsonMapper.writeValueAsString(eventData));
    }

    public void collectOverdueAndPublish(LocalDateTime now) {
        Boolean acquired =
                jdbcTemplate.queryForObject(
                        "SELECT pg_try_advisory_xact_lock(?)", Boolean.class, PUBLICATION_LOCK);
        if (!Boolean.TRUE.equals(acquired)) return;
        jdbcTemplate.update(
                """
INSERT INTO team_briefing_events(team_id,target_type,target_id,title,event_type,occurred_at,event_data)
SELECT task.team_id,'TASK',task.id,task.title,'TASK_BECAME_OVERDUE',
    GREATEST(task.due_at,task.created_at,(
        SELECT MAX(event.occurred_at) FROM team_briefing_events event
        WHERE event.target_type='TASK' AND event.target_id=task.id AND event.event_type='TASK_DUE_CHANGED')),
    jsonb_build_object('dueAt',task.due_at)
FROM tasks task WHERE task.status<>'DONE' AND task.due_at < ?
    AND NOT EXISTS (
        SELECT 1 FROM team_briefing_events recorded
        WHERE recorded.event_type='TASK_BECAME_OVERDUE' AND recorded.target_id=task.id
            AND (recorded.event_data->>'dueAt')::timestamp=task.due_at)

ON CONFLICT DO NOTHING
""",
                now);
        // 공개 순서를 커밋된 업무 이벤트에 부여해 늦은 커밋이 확인 기준 뒤에 남게 한다.
        jdbcTemplate.update(
                """
                WITH batch AS MATERIALIZED (
                    SELECT id,nextval('team_briefing_publication_position') AS assigned_position
                    FROM team_briefing_events WHERE position IS NULL ORDER BY id LIMIT ?
                )
                UPDATE team_briefing_events event SET position=batch.assigned_position
                FROM batch WHERE event.id=batch.id
                """,
                PUBLICATION_BATCH_SIZE);
        jdbcTemplate.update("DELETE FROM team_briefing_windows WHERE expires_at<=?", now);
    }
}
