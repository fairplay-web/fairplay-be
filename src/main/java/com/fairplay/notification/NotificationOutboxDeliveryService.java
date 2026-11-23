package com.fairplay.notification;

import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NotificationOutboxDeliveryService {
    private final JdbcTemplate jdbcTemplate;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final TaskDeadlineNotificationRepository taskDeadlineNotificationRepository;
    private final Clock clock;

    public record Candidate(long id, long teamId, NotificationType type, long targetId, Long taskId) { }

    @Transactional(readOnly = true)
    public List<Candidate> pending() {
        return jdbcTemplate.query("""
                SELECT id,team_id,type,target_id,task_id FROM personal_notification_outbox
                WHERE state='PENDING' AND available_at<=? ORDER BY id LIMIT 32
                """, (row, index) -> new Candidate(row.getLong("id"), row.getLong("team_id"),
                NotificationType.valueOf(row.getString("type")), row.getLong("target_id"),
                row.getObject("task_id", Long.class)), LocalDateTime.now(clock));
    }

    @Transactional
    public void deliver(Candidate candidate) {
        // Follow business locks before the outbox lock so deletion never waits in the opposite order.
        if (candidate.type().targetType().equals("EVALUATION_ROUND")) {
            lock("evaluation_rounds", candidate.targetId(), "FOR UPDATE");
        } else {
            teamLifecycleGuard.acquireSharedTeamLock(candidate.teamId());
            if (candidate.taskId() != null) lock("tasks", candidate.taskId(), "FOR SHARE");
            if (candidate.type() == NotificationType.TASK_COMMENT_CREATED) lock("task_comments", candidate.targetId(), "FOR SHARE");
            if (candidate.type() == NotificationType.CONTRIBUTION_REPORT_PUBLISHED) lock("contribution_reports", candidate.targetId(), "FOR SHARE");
            if (candidate.type().targetType().equals("TEAM_APPLICATION")) lock("team_memberships", candidate.targetId(), "FOR SHARE");
        }
        List<Long> claimed = jdbcTemplate.queryForList("""
                SELECT id FROM personal_notification_outbox WHERE id=? AND state='PENDING'
                    AND available_at<=? FOR UPDATE SKIP LOCKED
                """, Long.class, candidate.id(), LocalDateTime.now(clock));
        if (claimed.isEmpty()) return;
        boolean accessible = Boolean.TRUE.equals(jdbcTemplate.queryForObject("SELECT accessible FROM ("
                + NotificationQuery.projection("personal_notification_outbox") + ") item WHERE id=?", Boolean.class, candidate.id()));
        if (!accessible || !reminderStillDue(candidate)) {
            jdbcTemplate.update("UPDATE personal_notification_outbox SET state='CANCELLED' WHERE id=?", candidate.id());
            return;
        }
        jdbcTemplate.update("""
                INSERT INTO personal_notifications(recipient_id,actor_id,type,space_id,team_id,target_id,task_id,dedup_key,created_at)
                SELECT recipient_id,actor_id,type,space_id,team_id,target_id,task_id,dedup_key,?
                FROM personal_notification_outbox WHERE id=?
                ON CONFLICT(recipient_id,dedup_key) DO NOTHING
                """, LocalDateTime.now(clock), candidate.id());
        jdbcTemplate.update("UPDATE personal_notification_outbox SET state='DELIVERED' WHERE id=?", candidate.id());
    }

    @Transactional
    public void defer(long id) {
        jdbcTemplate.update("UPDATE personal_notification_outbox SET attempts=attempts+1,available_at=? WHERE id=? AND state='PENDING'",
                LocalDateTime.now(clock).plusSeconds(30), id);
    }

    private boolean reminderStillDue(Candidate candidate) {
        var taskDeadlineStage = TaskDeadlineStage.forType(candidate.type());
        if (taskDeadlineStage.isPresent()) {
            return taskDeadlineNotificationRepository.isDeliveryCurrent(candidate.id(), taskDeadlineStage.get(),
                    LocalDateTime.now(clock).toLocalDate());
        }
        if (candidate.type() != NotificationType.EVALUATION_DEADLINE_APPROACHING) return true;
        LocalDateTime now = LocalDateTime.now(clock);
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM personal_notification_outbox event
                    JOIN evaluation_rounds round ON round.id=event.target_id
                    JOIN evaluation_round_participants participant ON participant.round_id=round.id
                        AND participant.user_id=event.recipient_id
                    WHERE event.id=? AND round.status='OPEN' AND participant.submitted_at IS NULL
                        AND round.reminder_schedule_id=event.reminder_schedule_id
                        AND round.closes_at>? AND round.closes_at<=?)
                """, Boolean.class, candidate.id(), now, now.plusHours(24)));
    }

    private void lock(String table, long id, String lockMode) {
        jdbcTemplate.queryForList("SELECT id FROM " + table + " WHERE id=? " + lockMode, Long.class, id);
    }
}
