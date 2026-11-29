package com.fairplay.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class NotificationOutboxRepository {
    private final JdbcTemplate jdbcTemplate;

    public record Candidate(long id, long teamId, NotificationType type, long targetId, Long taskId) { }
    public record RoundRecipient(UUID userId, long teamId) { }

    List<Candidate> findPending(LocalDateTime asOf) {
        return jdbcTemplate.query("""
                SELECT id,team_id,type,target_id,task_id FROM personal_notification_outbox
                WHERE state='PENDING' AND available_at<=? ORDER BY id LIMIT 32
                """, (row, index) -> new Candidate(row.getLong("id"), row.getLong("team_id"),
                NotificationType.valueOf(row.getString("type")), row.getLong("target_id"),
                row.getObject("task_id", Long.class)), asOf);
    }

    boolean acquirePendingLock(long id, LocalDateTime asOf) {
        return !jdbcTemplate.queryForList("""
                SELECT id FROM personal_notification_outbox WHERE id=? AND state='PENDING'
                    AND available_at<=? FOR UPDATE SKIP LOCKED
                """, Long.class, id, asOf).isEmpty();
    }

    boolean isAccessible(long id) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("SELECT accessible FROM ("
                + NotificationQuery.projection("personal_notification_outbox") + ") item WHERE id=?", Boolean.class, id));
    }

    void cancel(long id) {
        jdbcTemplate.update("UPDATE personal_notification_outbox SET state='CANCELLED' WHERE id=?", id);
    }

    void deliver(long id, LocalDateTime deliveredAt) {
        jdbcTemplate.update("""
                INSERT INTO personal_notifications(recipient_id,actor_id,type,space_id,team_id,target_id,task_id,dedup_key,created_at)
                SELECT recipient_id,actor_id,type,space_id,team_id,target_id,task_id,dedup_key,?
                FROM personal_notification_outbox WHERE id=?
                ON CONFLICT(recipient_id,dedup_key) DO NOTHING
                """, deliveredAt, id);
        jdbcTemplate.update("UPDATE personal_notification_outbox SET state='DELIVERED' WHERE id=?", id);
    }

    void defer(long id, LocalDateTime availableAt) {
        jdbcTemplate.update("UPDATE personal_notification_outbox SET attempts=attempts+1,available_at=? WHERE id=? AND state='PENDING'",
                availableAt, id);
    }

    void lockRound(long id) {
        lock("evaluation_rounds", id, "FOR UPDATE");
    }

    void lockTask(long id) {
        lock("tasks", id, "FOR SHARE");
    }

    void lockComment(long id) {
        lock("task_comments", id, "FOR SHARE");
    }

    void lockReport(long id) {
        lock("contribution_reports", id, "FOR SHARE");
    }

    void lockApplication(long id) {
        lock("team_memberships", id, "FOR SHARE");
    }

    long findSpaceId(long teamId) {
        return jdbcTemplate.queryForObject("SELECT space_id FROM teams WHERE id=?", Long.class, teamId);
    }

    List<UUID> findTaskAssigneeIds(long taskId) {
        return jdbcTemplate.queryForList("SELECT user_id FROM task_assignments WHERE task_id=?", UUID.class, taskId);
    }

    List<UUID> findApprovedMemberIds(long teamId) {
        return jdbcTemplate.queryForList(
                "SELECT user_id FROM team_memberships WHERE team_id=? AND status='APPROVED'", UUID.class, teamId);
    }

    List<RoundRecipient> findRoundRecipients(long roundId) {
        return jdbcTemplate.query("SELECT user_id,team_id FROM evaluation_round_participants WHERE round_id=?",
                (row, index) -> new RoundRecipient(row.getObject("user_id", UUID.class), row.getLong("team_id")), roundId);
    }

    void enqueue(String event, UUID recipient, UUID actor, NotificationType type, long spaceId,
            long teamId, long targetId, Long taskId, UUID scheduleId, LocalDateTime createdAt) {
        jdbcTemplate.update("""
                INSERT INTO personal_notification_outbox
                    (recipient_id,actor_id,type,space_id,team_id,target_id,task_id,dedup_key,reminder_schedule_id,created_at,available_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(recipient_id,dedup_key) DO NOTHING
                """, recipient, actor, type.name(), spaceId, teamId, targetId, taskId, event, scheduleId, createdAt, createdAt);
    }

    void cancelTask(long taskId) {
        jdbcTemplate.update("UPDATE personal_notification_outbox SET state='CANCELLED' WHERE task_id=? AND state='PENDING'", taskId);
    }

    void cancelComment(long commentId) {
        jdbcTemplate.update("UPDATE personal_notification_outbox SET state='CANCELLED' WHERE type='TASK_COMMENT_CREATED' AND target_id=? AND state='PENDING'", commentId);
    }

    void cancelTeam(long teamId) {
        jdbcTemplate.update("UPDATE personal_notification_outbox SET state='CANCELLED' WHERE team_id=? AND state='PENDING'", teamId);
    }

    private void lock(String table, long id, String lockMode) {
        jdbcTemplate.queryForList("SELECT id FROM " + table + " WHERE id=? " + lockMode, Long.class, id);
    }
}
