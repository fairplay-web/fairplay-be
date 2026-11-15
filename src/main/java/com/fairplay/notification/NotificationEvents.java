package com.fairplay.notification;

import com.fairplay.task.entity.TaskStatus;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class NotificationEvents {
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public void taskChanged(UUID actorId, long teamId, long taskId, Map<UUID, Integer> before,
            Map<UUID, Integer> after, boolean deadlineChanged) {
        UUID eventId = UUID.randomUUID();
        long spaceId = spaceId(teamId);
        for (UUID recipient : after.keySet()) {
            if (!before.containsKey(recipient)) {
                enqueue(eventId.toString(), recipient, actorId, NotificationType.TASK_ASSIGNED, spaceId, teamId, taskId, taskId, null);
            } else if (deadlineChanged || !Objects.equals(before.get(recipient), after.get(recipient))) {
                enqueue(eventId.toString(), recipient, actorId, NotificationType.TASK_UPDATED, spaceId, teamId, taskId, taskId, null);
            }
        }
        for (UUID recipient : before.keySet()) {
            if (!after.containsKey(recipient)) {
                enqueue(eventId.toString(), recipient, actorId, NotificationType.TASK_UNASSIGNED, spaceId, teamId, taskId, taskId, null);
            }
        }
    }

    public void taskStatusChanged(UUID actorId, long teamId, long taskId, TaskStatus before,
            TaskStatus after, Set<UUID> assignees) {
        if (before == after) return;
        NotificationType type;
        if (after == TaskStatus.DONE) type = NotificationType.TASK_COMPLETED;
        else if (after == TaskStatus.REVISING) type = NotificationType.TASK_REVISING;
        else return;
        String event = UUID.randomUUID().toString();
        long spaceId = spaceId(teamId);
        for (UUID recipient : assignees) {
            enqueue(event, recipient, actorId, type, spaceId, teamId, taskId, taskId, null);
        }
    }

    public void commentCreated(UUID actorId, long teamId, long taskId, long commentId) {
        String event = UUID.randomUUID().toString();
        long spaceId = spaceId(teamId);
        for (UUID recipient : jdbcTemplate.queryForList("SELECT user_id FROM task_assignments WHERE task_id=?", UUID.class, taskId)) {
            enqueue(event, recipient, actorId, NotificationType.TASK_COMMENT_CREATED, spaceId, teamId, commentId, taskId, null);
        }
    }

    public void applicationDecided(UUID actorId, UUID recipient, long teamId, long applicationId, boolean approved) {
        enqueue(UUID.randomUUID().toString(), recipient, actorId, approved
                ? NotificationType.TEAM_APPLICATION_APPROVED : NotificationType.TEAM_APPLICATION_REJECTED,
                spaceId(teamId), teamId, applicationId, null, null);
    }

    public void roundOpened(long roundId, long spaceId) {
        String event = "round-opened:" + roundId;
        jdbcTemplate.query("SELECT user_id,team_id FROM evaluation_round_participants WHERE round_id=?", row -> {
            enqueue(event, row.getObject("user_id", UUID.class), null, NotificationType.EVALUATION_ROUND_OPENED,
                    spaceId, row.getLong("team_id"), roundId, null, null);
        }, roundId);
    }

    public void reportPublished(UUID actorId, long teamId, long reportId) {
        String event = UUID.randomUUID().toString();
        long spaceId = spaceId(teamId);
        for (UUID recipient : jdbcTemplate.queryForList(
                "SELECT user_id FROM team_memberships WHERE team_id=? AND status='APPROVED'", UUID.class, teamId)) {
            enqueue(event, recipient, actorId, NotificationType.CONTRIBUTION_REPORT_PUBLISHED,
                    spaceId, teamId, reportId, null, null);
        }
    }

    public void reminder(UUID recipient, long roundId, long spaceId, long teamId, UUID scheduleId) {
        enqueue("reminder:" + roundId + ":" + scheduleId, recipient, null,
                NotificationType.EVALUATION_DEADLINE_APPROACHING, spaceId, teamId, roundId, null, scheduleId);
    }

    public void cancelTask(long taskId) {
        jdbcTemplate.update("UPDATE personal_notification_outbox SET state='CANCELLED' WHERE task_id=? AND state='PENDING'", taskId);
    }

    public void cancelComment(long commentId) {
        jdbcTemplate.update("UPDATE personal_notification_outbox SET state='CANCELLED' WHERE type='TASK_COMMENT_CREATED' AND target_id=? AND state='PENDING'", commentId);
    }

    public void cancelTeam(long teamId) {
        jdbcTemplate.update("UPDATE personal_notification_outbox SET state='CANCELLED' WHERE team_id=? AND state='PENDING'", teamId);
    }

    private long spaceId(long teamId) {
        return jdbcTemplate.queryForObject("SELECT space_id FROM teams WHERE id=?", Long.class, teamId);
    }

    private void enqueue(String event, UUID recipient, UUID actor, NotificationType type, long spaceId,
            long teamId, long targetId, Long taskId, UUID scheduleId) {
        if (recipient.equals(actor)) return;
        LocalDateTime now = LocalDateTime.now(clock);
        jdbcTemplate.update("""
                INSERT INTO personal_notification_outbox
                    (recipient_id,actor_id,type,space_id,team_id,target_id,task_id,dedup_key,reminder_schedule_id,created_at,available_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(recipient_id,dedup_key) DO NOTHING
                """, recipient, actor, type.name(), spaceId, teamId, targetId, taskId, event, scheduleId, now, now);
    }
}
