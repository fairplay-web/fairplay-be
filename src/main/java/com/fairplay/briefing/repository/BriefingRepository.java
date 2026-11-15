package com.fairplay.briefing.repository;

import com.fairplay.briefing.dto.BriefingEventType;
import com.fairplay.briefing.exception.TeamBriefingException;
import com.fairplay.task.entity.TaskStatus;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Repository
@RequiredArgsConstructor
public class BriefingRepository {
    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;
    private final JsonMapper jsonMapper;

    public record Checkpoint(long position, LocalDateTime lastReadAt) {}

    public record Window(
            UUID token,
            UUID userId,
            long teamId,
            long afterPosition,
            long throughPosition,
            LocalDateTime asOf,
            LocalDateTime expiresAt) {}

    public record Event(
            long position,
            String targetType,
            long targetId,
            String title,
            BriefingEventType type,
            Long commentId,
            LocalDateTime occurredAt,
            JsonNode data,
            TaskStatus currentStatus,
            LocalDateTime dueAt) {}

    public Checkpoint findCheckpoint(UUID userId, long teamId) {
        return namedParameterJdbcTemplate
                .query(
                        """
SELECT position,last_read_at FROM team_briefing_checkpoints WHERE user_id=:userId AND team_id=:teamId
""",
                        Map.of("userId", userId, "teamId", teamId),
                        (row, rowNumber) ->
                                new Checkpoint(
                                        row.getLong("position"),
                                        row.getObject("last_read_at", LocalDateTime.class)))
                .stream()
                .findFirst()
                .orElse(null);
    }

    public long latestPublishedPosition() {
        return namedParameterJdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(position),0) FROM team_briefing_events", Map.of(), Long.class);
    }

    public List<Event> findVisibleEvents(
            long teamId, long afterPosition, long throughPosition, LocalDateTime firstVisitSince) {
        var parameters =
                new MapSqlParameterSource()
                        .addValue("teamId", teamId)
                        .addValue("afterPosition", afterPosition)
                        .addValue("throughPosition", throughPosition)
                        .addValue("firstVisitSince", firstVisitSince, Types.TIMESTAMP);
        return namedParameterJdbcTemplate.query(
                """
SELECT event.position,event.target_type,event.target_id,event.event_type,event.comment_id,
       event.occurred_at,event.event_data::text,COALESCE(task.title,material.title) AS current_title,
       task.status,task.due_at
FROM team_briefing_events event
LEFT JOIN tasks task ON event.target_type='TASK' AND task.id=event.target_id AND task.team_id=:teamId
LEFT JOIN deliverables material ON event.target_type='DELIVERABLE'
    AND material.id=event.target_id AND material.team_id=:teamId
WHERE event.team_id=:teamId AND event.position>:afterPosition AND event.position<=:throughPosition
    AND (CAST(:firstVisitSince AS timestamp) IS NULL OR event.occurred_at>=:firstVisitSince)
    AND (task.id IS NOT NULL OR material.id IS NOT NULL)
    AND (event.event_type<>'TASK_COMMENT_CREATED' OR EXISTS(
        SELECT 1 FROM task_comments comment WHERE comment.id=event.comment_id AND comment.task_id=task.id))
    AND (event.event_type<>'TASK_BECAME_OVERDUE' OR
        (task.status<>'DONE' AND (event.event_data->>'dueAt')::timestamp=task.due_at))
ORDER BY event.position
""",
                parameters,
                (row, rowNumber) ->
                        new Event(
                                row.getLong("position"),
                                row.getString("target_type"),
                                row.getLong("target_id"),
                                row.getString("current_title"),
                                BriefingEventType.valueOf(row.getString("event_type")),
                                row.getObject("comment_id", Long.class),
                                row.getObject("occurred_at", LocalDateTime.class),
                                jsonMapper.readTree(row.getString("event_data")),
                                row.getString("status") == null
                                        ? null
                                        : TaskStatus.valueOf(row.getString("status")),
                                row.getObject("due_at", LocalDateTime.class)));
    }

    public void saveWindow(Window window) {
        namedParameterJdbcTemplate.update(
                """
INSERT INTO team_briefing_windows(token,user_id,team_id,after_position,through_position,as_of,expires_at)
VALUES (:token,:userId,:teamId,:afterPosition,:throughPosition,:asOf,:expiresAt)
""",
                windowParameters(window));
    }

    public Window findWindow(UUID token) {
        return namedParameterJdbcTemplate
                .query(
                        "SELECT * FROM team_briefing_windows WHERE token=:token",
                        Map.of("token", token),
                        (row, rowNumber) ->
                                new Window(
                                        token,
                                        row.getObject("user_id", UUID.class),
                                        row.getLong("team_id"),
                                        row.getLong("after_position"),
                                        row.getLong("through_position"),
                                        row.getObject("as_of", LocalDateTime.class),
                                        row.getObject("expires_at", LocalDateTime.class)))
                .stream()
                .findFirst()
                .orElseThrow(TeamBriefingException::expired);
    }

    public void acknowledge(Window window) {
        namedParameterJdbcTemplate.update(
                """
INSERT INTO team_briefing_checkpoints(user_id,team_id,position,last_read_at)
VALUES (:userId,:teamId,:throughPosition,:asOf)
ON CONFLICT(user_id,team_id) DO UPDATE SET
    position=GREATEST(team_briefing_checkpoints.position,excluded.position),
    last_read_at=GREATEST(team_briefing_checkpoints.last_read_at,excluded.last_read_at)
""",
                windowParameters(window));
    }

    public Map<String, Long> findItemReadPositions(UUID userId, long teamId) {
        return namedParameterJdbcTemplate.query(
                "SELECT item_id,position FROM team_briefing_item_reads WHERE user_id=:userId AND team_id=:teamId",
                Map.of("userId", userId, "teamId", teamId),
                rows -> {
                    Map<String, Long> positions = new java.util.HashMap<>();
                    while (rows.next()) positions.put(rows.getString("item_id"), rows.getLong("position"));
                    return positions;
                });
    }

    public void acknowledgeItem(Window window, String itemId) {
        namedParameterJdbcTemplate.update(
                """
INSERT INTO team_briefing_item_reads(user_id,team_id,item_id,position)
VALUES (:userId,:teamId,:itemId,:throughPosition)
ON CONFLICT(user_id,team_id,item_id) DO UPDATE SET
    position=GREATEST(team_briefing_item_reads.position,excluded.position)
""",
                windowParameters(window).addValue("itemId", itemId));
    }

    private MapSqlParameterSource windowParameters(Window window) {
        return new MapSqlParameterSource()
                .addValue("token", window.token())
                .addValue("userId", window.userId())
                .addValue("teamId", window.teamId())
                .addValue("afterPosition", window.afterPosition())
                .addValue("throughPosition", window.throughPosition())
                .addValue("asOf", window.asOf())
                .addValue("expiresAt", window.expiresAt());
    }
}
