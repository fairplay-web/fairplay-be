package com.fairplay.assistant;

import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AssistantEventRepository {
    private final JdbcTemplate jdbc;

    public void insertTeamChange(UUID actor, long teamId, String targetType, long targetId, String title,
            String changeType, String fromStatus, String toStatus, Long commentId, LocalDateTime occurredAt) {
        jdbc.update("""
                INSERT INTO assistant_events(space_id,team_id,actor_id,target_type,target_id,title,
                    change_type,from_status,to_status,comment_id,occurred_at)
                SELECT space_id,id,?,?,?,?,?,?,?,?,? FROM teams WHERE id=?
                """, actor, targetType, targetId, title, changeType, fromStatus, toStatus, commentId, occurredAt, teamId);
    }

    public void insertAnnouncement(UUID actor, long spaceId, long id, String title, String changeType, LocalDateTime occurredAt) {
        jdbc.update("""
                INSERT INTO assistant_events(space_id,actor_id,target_type,target_id,title,change_type,occurred_at)
                VALUES (?,?,'ANNOUNCEMENT',?,?,?,?)
                """, spaceId, actor, id, title, changeType, occurredAt);
    }

    public void publishCommittedEvents(LocalDateTime now) {
        // 발행 트랜잭션을 직렬화해 공개 순서와 커밋 순서가 역전되지 않게 한다.
        Boolean acquired = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(684711209)", Boolean.class);
        if (!Boolean.TRUE.equals(acquired)) return;
        var ids = jdbc.queryForList("SELECT id FROM assistant_events WHERE position IS NULL ORDER BY id LIMIT 500", Long.class);
        for (Long id : ids) jdbc.update("UPDATE assistant_events SET position=nextval('assistant_publication_position') WHERE id=?", id);
        jdbc.update("DELETE FROM assistant_briefings WHERE expires_at<=?", now);
    }
}
