package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.assistant.AssistantBriefingResponse.PendingEvaluation;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AssistantBriefingRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public record AcknowledgementCheckpoint(long position, LocalDateTime acknowledgedAt) {}
    public record BriefingWindow(UUID token, AssistantContext context, long afterPosition, long throughPosition,
                         LocalDateTime firstVisitSince, LocalDateTime asOf, LocalDateTime expiresAt) {}

    public AcknowledgementCheckpoint findAcknowledgementCheckpoint(AssistantContext context) {
        return jdbc.query("""
                SELECT position,acknowledged_at FROM assistant_acknowledgements
                WHERE user_id=:userId AND space_id=:spaceId AND view=:view AND team_key=:teamKey
                """, contextParameters(context), (row, index) -> new AcknowledgementCheckpoint(row.getLong(1),
                row.getObject(2, LocalDateTime.class))).stream().findFirst().orElse(null);
    }

    public long latestPublishedPosition() {
        return jdbc.queryForObject("SELECT COALESCE(MAX(position),0) FROM assistant_events", Map.of(), Long.class);
    }

    public void save(BriefingWindow window) {
        jdbc.update("""
                INSERT INTO assistant_briefings(token,user_id,space_id,view,scope,team_id,from_position,
                    through_position,since_at,as_of,expires_at)
                VALUES (:token,:userId,:spaceId,:view,:scope,:teamId,:from,:through,:since,:asOf,:expires)
                """, windowParameters(window).addValue("scope", window.context().scope().name())
                .addValue("asOf", window.asOf()).addValue("expires", window.expiresAt()));
    }

    public BriefingWindow findBriefingWindow(UUID token) {
        return jdbc.query("SELECT * FROM assistant_briefings WHERE token=:token", Map.of("token", token),
                (row, index) -> new BriefingWindow(token, new AssistantContext(row.getObject("user_id", UUID.class),
                        row.getLong("space_id"), View.valueOf(row.getString("view")), Scope.valueOf(row.getString("scope")),
                        row.getObject("team_id", Long.class)), row.getLong("from_position"), row.getLong("through_position"),
                        row.getObject("since_at", LocalDateTime.class), row.getObject("as_of", LocalDateTime.class),
                        row.getObject("expires_at", LocalDateTime.class))).stream().findFirst().orElseThrow(AssistantException::expired);
    }

    public AcknowledgementCheckpoint acknowledge(BriefingWindow window) {
        return jdbc.queryForObject("""
                INSERT INTO assistant_acknowledgements(user_id,space_id,view,team_key,position,acknowledged_at)
                VALUES (:userId,:spaceId,:view,:teamKey,:through,:asOf)
                ON CONFLICT(user_id,space_id,view,team_key) DO UPDATE
                  SET position=GREATEST(assistant_acknowledgements.position,excluded.position),
                      acknowledged_at=GREATEST(assistant_acknowledgements.acknowledged_at,excluded.acknowledged_at)
                RETURNING position, acknowledged_at
                """, windowParameters(window).addValue("asOf", window.asOf()),
                (row, rowNumber) -> new AcknowledgementCheckpoint(row.getLong("position"),
                        row.getObject("acknowledged_at", LocalDateTime.class)));
    }

    public List<PendingEvaluation> pendingEvaluations(AssistantContext context, LocalDateTime asOf) {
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
                .addValue("view", context.view().name()).addValue("teamId", context.teamId(), Types.BIGINT)
                .addValue("teamKey", context.teamId() == null ? 0 : context.teamId());
    }

    private MapSqlParameterSource windowParameters(BriefingWindow window) {
        return contextParameters(window.context()).addValue("token", window.token()).addValue("from", window.afterPosition())
                .addValue("through", window.throughPosition())
                .addValue("since", window.firstVisitSince(), Types.TIMESTAMP);
    }
}
