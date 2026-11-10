package com.fairplay.assistant;

import com.fairplay.announcement.entity.Announcement;
import com.fairplay.task.entity.TaskStatus;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AssistantEventRepository {
    private final JdbcTemplate jdbc;

    private static final long PUBLICATION_LOCK = 684711209L;
    private static final int PUBLICATION_BATCH_SIZE = 500;

    enum TargetType { TASK, DELIVERABLE }
    enum ChangeType { CREATED, STATUS_CHANGED, COMMENT_ADDED, UPDATED }

    record TeamChange(UUID actorId, long teamId, TargetType targetType, long targetId, String title,
                      ChangeType changeType, LocalDateTime occurredAt, TaskStatus previousStatus,
                      TaskStatus currentStatus, Long commentId) {}

    void insertTeamChange(TeamChange change) {
        jdbc.update("""
                INSERT INTO assistant_events(space_id,team_id,actor_id,target_type,target_id,title,
                    change_type,from_status,to_status,comment_id,occurred_at)
                SELECT space_id,id,?,?,?,?,?,?,?,?,? FROM teams WHERE id=?
                """, change.actorId(), change.targetType().name(), change.targetId(), change.title(),
                change.changeType().name(), statusName(change.previousStatus()), statusName(change.currentStatus()),
                change.commentId(), change.occurredAt(), change.teamId());
    }

    void insertAnnouncement(UUID actorId, Announcement announcement, ChangeType changeType, LocalDateTime occurredAt) {
        jdbc.update("""
                INSERT INTO assistant_events(space_id,actor_id,target_type,target_id,title,change_type,occurred_at)
                VALUES (?,?,'ANNOUNCEMENT',?,?,?,?)
                """, announcement.getSpaceId(), actorId, announcement.getId(), announcement.getTitle(),
                changeType.name(), occurredAt);
    }

    public void publishCommittedEvents(LocalDateTime now) {
        // 발행 트랜잭션을 직렬화해 공개 순서와 커밋 순서가 역전되지 않게 한다.
        Boolean acquired = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class, PUBLICATION_LOCK);
        if (!Boolean.TRUE.equals(acquired)) return;
        jdbc.update("""
                WITH batch AS MATERIALIZED (
                    SELECT id, nextval('assistant_publication_position') AS assigned_position
                    FROM assistant_events WHERE position IS NULL ORDER BY id LIMIT ?
                )
                UPDATE assistant_events event SET position=batch.assigned_position
                FROM batch WHERE event.id=batch.id
                """, PUBLICATION_BATCH_SIZE);
        jdbc.update("DELETE FROM assistant_briefings WHERE expires_at<=?", now);
    }

    private String statusName(TaskStatus status) {
        return status == null ? null : status.name();
    }
}
