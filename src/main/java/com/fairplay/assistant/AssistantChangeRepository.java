package com.fairplay.assistant;

import com.fairplay.assistant.AssistantBriefingRepository.BriefingWindow;
import com.fairplay.assistant.AssistantBriefingResponse.Actor;
import com.fairplay.assistant.AssistantBriefingResponse.Change;
import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.assistant.AssistantEventRepository.ChangeType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class AssistantChangeRepository {
    private static final String CHANGE_PAGE_QUERY = """
            WITH visible AS (
              SELECT event.* FROM assistant_events event
              WHERE event.space_id=:spaceId AND event.position>:afterPosition AND event.position<=:throughPosition
                AND (CAST(:firstVisitSince AS timestamp) IS NULL OR event.occurred_at>=:firstVisitSince)
                AND (:includeComments OR event.change_type<>'COMMENT_ADDED')
                AND (event.target_type='ANNOUNCEMENT' OR :allTeams OR event.team_id=:teamId)
                AND (event.change_type<>'COMMENT_ADDED' OR EXISTS(SELECT 1 FROM task_comments comment WHERE comment.id=event.comment_id))
                AND ((event.target_type='TASK' AND EXISTS(SELECT 1 FROM tasks WHERE id=event.target_id AND team_id=event.team_id))
                  OR (event.target_type='DELIVERABLE' AND EXISTS(SELECT 1 FROM deliverables WHERE id=event.target_id AND team_id=event.team_id))
                  OR (event.target_type='ANNOUNCEMENT' AND EXISTS(SELECT 1 FROM space_announcements WHERE id=event.target_id AND space_id=event.space_id)))
            ), grouped AS (
              SELECT target_type,target_id,MAX(position) AS last_position FROM visible GROUP BY target_type,target_id
            ), page AS (
              SELECT target_type, target_id, last_position FROM grouped
              WHERE (CAST(:beforePosition AS bigint) IS NULL OR last_position < :beforePosition)
              ORDER BY last_position DESC LIMIT :pageLimit
            ), totals AS (
              SELECT COUNT(*) AS total_count FROM grouped
            )
            SELECT totals.total_count, page.last_position, event.target_type, event.target_id, event.team_id,
                   event.title, event.change_type, event.actor_id, event.from_status, event.to_status,
                   event.comment_id, event.occurred_at, person.name AS actor_name, team.name AS team_name
            FROM totals LEFT JOIN page ON TRUE
            LEFT JOIN visible event USING (target_type, target_id)
            LEFT JOIN users person ON person.id=event.actor_id
            LEFT JOIN teams team ON team.id=event.team_id
            ORDER BY page.last_position DESC, event.position
            """;

    private final NamedParameterJdbcTemplate jdbc;

    ChangePage findPage(BriefingWindow window, Long beforePosition, int pageSize) {
        AssistantContext context = window.context();
        boolean includeComments = context.view() == View.MEMBER;
        var parameters = new MapSqlParameterSource()
                .addValue("spaceId", context.spaceId())
                .addValue("teamId", context.teamId(), Types.BIGINT)
                .addValue("includeComments", includeComments)
                .addValue("allTeams", context.view() == View.MANAGER && context.scope() == Scope.SPACE)
                .addValue("afterPosition", window.afterPosition())
                .addValue("throughPosition", window.throughPosition())
                .addValue("firstVisitSince", window.firstVisitSince(), Types.TIMESTAMP)
                .addValue("beforePosition", beforePosition, Types.BIGINT)
                .addValue("pageLimit", pageSize + 1);
        ResultSetExtractor<ChangePage> pageReader = rows -> readPage(rows, pageSize, includeComments);
        return jdbc.query(CHANGE_PAGE_QUERY, parameters, pageReader);
    }

    private ChangePage readPage(ResultSet rows, int pageSize, boolean includeComments) throws SQLException {
        Map<Long, ChangeGroup> groupsByPosition = new LinkedHashMap<>();
        long totalCount = 0;
        while (rows.next()) {
            totalCount = rows.getLong("total_count");
            Long lastPosition = rows.getObject("last_position", Long.class);
            if (lastPosition == null) break;
            ChangeGroup group = groupsByPosition.get(lastPosition);
            if (group == null) {
                group = new ChangeGroup(rows);
                groupsByPosition.put(lastPosition, group);
            }
            group.addEvent(rows);
        }
        var items = groupsByPosition.values().stream().limit(pageSize)
                .map(group -> group.toResponse(includeComments)).toList();
        Long nextPosition = groupsByPosition.size() > pageSize
                ? groupsByPosition.keySet().stream().skip(pageSize - 1L).findFirst().orElseThrow() : null;
        return new ChangePage(items, totalCount, nextPosition);
    }

    record ChangePage(List<Change> items, long totalCount, Long nextPosition) {}

    private static class ChangeGroup {
        private final String targetType;
        private final long targetId;
        private final Long teamId;
        private final String teamName;
        private final Set<ChangeType> changeTypes = new LinkedHashSet<>();
        private final Map<UUID, Actor> actorsById = new LinkedHashMap<>();
        private final Set<Long> commentIds = new HashSet<>();
        private String title;
        private String fromStatus;
        private String toStatus;
        private LocalDateTime lastChangedAt;

        ChangeGroup(ResultSet event) throws SQLException {
            this.targetType = event.getString("target_type");
            this.targetId = event.getLong("target_id");
            this.teamId = event.getObject("team_id", Long.class);
            this.teamName = event.getString("team_name");
        }

        void addEvent(ResultSet event) throws SQLException {
            title = event.getString("title");
            lastChangedAt = event.getObject("occurred_at", LocalDateTime.class);
            UUID actorId = event.getObject("actor_id", UUID.class);
            if (actorId != null) actorsById.put(actorId, new Actor(actorId, event.getString("actor_name")));

            ChangeType changeType = ChangeType.valueOf(event.getString("change_type"));
            changeTypes.add(changeType);
            if (changeType == ChangeType.STATUS_CHANGED) {
                if (fromStatus == null) fromStatus = event.getString("from_status");
                toStatus = event.getString("to_status");
            }
            if (changeType == ChangeType.COMMENT_ADDED) commentIds.add(event.getLong("comment_id"));
        }

        Change toResponse(boolean includeComments) {
            var types = changeTypes.stream().map(ChangeType::name).toList();
            return new Change(targetType, targetId, teamId, teamName, title, types, List.copyOf(actorsById.values()),
                    fromStatus, toStatus, includeComments ? (long) commentIds.size() : null, lastChangedAt);
        }
    }
}
