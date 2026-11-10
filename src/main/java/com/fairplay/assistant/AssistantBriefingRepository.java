package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.assistant.AssistantBriefingResponse.*;
import com.fairplay.common.api.ApiException;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.HashSet;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AssistantBriefingRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public record Checkpoint(long position, LocalDateTime at) {}
    public record Window(UUID token, AssistantContext context, long from, long through,
                         LocalDateTime since, LocalDateTime asOf, LocalDateTime expiresAt) {}
    public record Page(List<Change> items, long totalCount, Long nextPosition) {}

    public byte[] cursorKey() {
        return jdbc.queryForObject("SELECT secret FROM personal_notification_cursor_key WHERE id=1", Map.of(), byte[].class);
    }

    public Checkpoint checkpoint(AssistantContext context) {
        return jdbc.query("""
                SELECT position,acknowledged_at FROM assistant_acknowledgements
                WHERE user_id=:userId AND space_id=:spaceId AND view=:view AND team_key=:teamKey
                """, contextParameters(context), (row, index) -> new Checkpoint(row.getLong(1),
                row.getObject(2, LocalDateTime.class))).stream().findFirst().orElse(null);
    }

    public long upperPosition() {
        return jdbc.queryForObject("SELECT COALESCE(MAX(position),0) FROM assistant_events", Map.of(), Long.class);
    }

    public void save(Window window) {
        jdbc.update("""
                INSERT INTO assistant_briefings(token,user_id,space_id,view,scope,team_id,from_position,
                    through_position,since_at,as_of,expires_at)
                VALUES (:token,:userId,:spaceId,:view,:scope,:teamId,:from,:through,:since,:asOf,:expires)
                """, windowParameters(window).addValue("scope", window.context().scope().name())
                .addValue("asOf", window.asOf()).addValue("expires", window.expiresAt()));
    }

    public Window window(UUID token) {
        return jdbc.query("SELECT * FROM assistant_briefings WHERE token=:token", Map.of("token", token),
                (row, index) -> new Window(token, new AssistantContext(row.getObject("user_id", UUID.class),
                        row.getLong("space_id"), View.valueOf(row.getString("view")), Scope.valueOf(row.getString("scope")),
                        row.getObject("team_id", Long.class)), row.getLong("from_position"), row.getLong("through_position"),
                        row.getObject("since_at", LocalDateTime.class), row.getObject("as_of", LocalDateTime.class),
                        row.getObject("expires_at", LocalDateTime.class))).stream().findFirst().orElseThrow(AssistantException::expired);
    }

    public Checkpoint acknowledge(Window window) {
        jdbc.update("""
                INSERT INTO assistant_acknowledgements(user_id,space_id,view,team_key,position,acknowledged_at)
                VALUES (:userId,:spaceId,:view,:teamKey,:through,:asOf)
                ON CONFLICT(user_id,space_id,view,team_key) DO UPDATE
                  SET position=GREATEST(assistant_acknowledgements.position,excluded.position),
                      acknowledged_at=GREATEST(assistant_acknowledgements.acknowledged_at,excluded.acknowledged_at)
                """, windowParameters(window).addValue("asOf", window.asOf()));
        return checkpoint(window.context());
    }

    private static final String VISIBLE = """
            WITH visible AS (
              SELECT event.* FROM assistant_events event
              WHERE event.space_id=:spaceId AND event.position>:from AND event.position<=:through
                AND (CAST(:since AS timestamp) IS NULL OR event.occurred_at>=:since)
                AND (:view<>'MANAGER' OR event.change_type<>'COMMENT_ADDED')
                AND (event.target_type='ANNOUNCEMENT' OR :allTeams OR event.team_id=:teamId)
                AND (event.change_type<>'COMMENT_ADDED' OR EXISTS(SELECT 1 FROM task_comments comment WHERE comment.id=event.comment_id))
                AND ((event.target_type='TASK' AND EXISTS(SELECT 1 FROM tasks WHERE id=event.target_id AND team_id=event.team_id))
                  OR (event.target_type='DELIVERABLE' AND EXISTS(SELECT 1 FROM deliverables WHERE id=event.target_id AND team_id=event.team_id))
                  OR (event.target_type='ANNOUNCEMENT' AND EXISTS(SELECT 1 FROM space_announcements WHERE id=event.target_id AND space_id=event.space_id)))
            ), grouped AS (
              SELECT target_type,target_id,MAX(position) AS last_position FROM visible GROUP BY target_type,target_id
            )
            """;

    public Page changes(Window window, Long before, int size) {
        var parameters = windowParameters(window).addValue("before", before, java.sql.Types.BIGINT).addValue("size", size + 1);
        long total = jdbc.queryForObject(VISIBLE + "SELECT COUNT(*) FROM grouped", parameters, Long.class);
        var keys = jdbc.query(VISIBLE + """
                SELECT last_position FROM grouped WHERE (:before IS NULL OR last_position<:before)
                ORDER BY last_position DESC LIMIT :size
                """, parameters, (row, index) -> row.getLong(1));
        boolean hasNext = keys.size() > size;
        if (hasNext) keys = keys.subList(0, size);
        if (keys.isEmpty()) return new Page(List.of(), total, null);
        parameters.addValue("positions", keys);
        Map<Long, ChangeGroup> groups = new LinkedHashMap<>();
        jdbc.query(VISIBLE + """
                SELECT event.*,grouped.last_position,person.name AS actor_name,team.name AS team_name
                FROM visible event JOIN grouped USING(target_type,target_id)
                LEFT JOIN users person ON person.id=event.actor_id LEFT JOIN teams team ON team.id=event.team_id
                WHERE grouped.last_position IN (:positions) ORDER BY grouped.last_position DESC,event.position
                """, parameters, row -> {
            long key = row.getLong("last_position");
            ChangeGroup group = groups.get(key);
            if (group == null) {
                group = new ChangeGroup(row.getString("target_type"), row.getLong("target_id"),
                        row.getObject("team_id", Long.class), row.getString("team_name"));
                groups.put(key, group);
            }
            group.title = row.getString("title");
            String change = row.getString("change_type");
            group.types.add(change);
            UUID actor = row.getObject("actor_id", UUID.class);
            if (actor != null) group.actors.put(actor, new Actor(actor, row.getString("actor_name")));
            if (change.equals("STATUS_CHANGED")) {
                if (group.fromStatus == null) group.fromStatus = row.getString("from_status");
                group.toStatus = row.getString("to_status");
            }
            if (change.equals("COMMENT_ADDED")) group.comments.add(row.getLong("comment_id"));
            group.lastChangedAt = row.getObject("occurred_at", LocalDateTime.class);
        });
        boolean manager = window.context().view() == View.MANAGER;
        return new Page(groups.values().stream().map(group -> group.response(manager)).toList(), total,
                hasNext ? keys.getLast() : null);
    }

    public List<PendingEvaluation> pendingEvaluations(AssistantContext context, LocalDateTime asOf) {
        if (context.view() == View.MANAGER || context.teamId() == null) return List.of();
        return jdbc.query("""
                SELECT round.id,round.type,round.space_id,participant.team_id,team.name,round.closes_at
                FROM evaluation_round_participants participant JOIN evaluation_rounds round ON round.id=participant.round_id
                JOIN teams team ON team.id=participant.team_id
                WHERE participant.user_id=:userId AND participant.team_id=:teamId AND participant.submitted_at IS NULL
                  AND round.space_id=:spaceId AND round.status='OPEN' AND round.opens_at<=:asOf
                  AND round.closes_at>:asOf AND round.closes_at<=:until
                ORDER BY round.closes_at,round.id
                """, contextParameters(context).addValue("asOf", asOf).addValue("until", asOf.plusHours(24)),
                (row, index) -> new PendingEvaluation(row.getLong(1), row.getString(2), row.getLong(3), row.getLong(4),
                        row.getString(5), row.getObject(6, LocalDateTime.class)));
    }

    private MapSqlParameterSource contextParameters(AssistantContext context) {
        return new MapSqlParameterSource().addValue("userId", context.userId()).addValue("spaceId", context.spaceId())
                .addValue("view", context.view().name()).addValue("teamId", context.teamId(), java.sql.Types.BIGINT)
                .addValue("teamKey", context.teamId() == null ? 0 : context.teamId());
    }

    private MapSqlParameterSource windowParameters(Window window) {
        return contextParameters(window.context()).addValue("token", window.token()).addValue("from", window.from())
                .addValue("through", window.through()).addValue("since", window.since(), java.sql.Types.TIMESTAMP)
                .addValue("allTeams", window.context().view() == View.MANAGER && window.context().scope() == Scope.SPACE);
    }

    private static class ChangeGroup {
        final String type;
        final long id;
        final Long teamId;
        final String teamName;
        final Set<String> types = new LinkedHashSet<>();
        final Map<UUID, Actor> actors = new LinkedHashMap<>();
        final Set<Long> comments = new HashSet<>();
        String title, fromStatus, toStatus;
        LocalDateTime lastChangedAt;
        ChangeGroup(String type, long id, Long teamId, String teamName) {
            this.type = type; this.id = id; this.teamId = teamId; this.teamName = teamName;
        }
        Change response(boolean manager) {
            return new Change(type, id, teamId, teamName, title, List.copyOf(types), List.copyOf(actors.values()),
                    fromStatus, toStatus, manager ? null : (long) comments.size(), lastChangedAt);
        }
    }
}
