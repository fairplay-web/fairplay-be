package com.fairplay.notification;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class TaskDeadlineNotificationRepository {
    private final JdbcTemplate jdbcTemplate;

    public record Candidate(long taskId, long teamId, TaskDeadlineStage stage) { }

    private static final String CURRENT_ASSIGNEES = """
            FROM tasks task
            JOIN teams team ON team.id=task.team_id
            JOIN task_assignments assignment ON assignment.task_id=task.id
            JOIN team_memberships team_member ON team_member.team_id=task.team_id
                AND team_member.user_id=assignment.user_id AND team_member.status='APPROVED'
            JOIN space_memberships space_member ON space_member.space_id=team.space_id
                AND space_member.user_id=assignment.user_id
            """;

    List<Candidate> findCandidates(TaskDeadlineStage stage, LocalDate notificationDate) {
        LocalDate dueDate = stage.dueDateOn(notificationDate);
        return jdbcTemplate.query("SELECT DISTINCT task.id,task.team_id " + CURRENT_ASSIGNEES + """
                WHERE task.status IN ('TODO','IN_PROGRESS','REVISING')
                    AND task.due_at>=? AND task.due_at<?
                    AND NOT EXISTS (SELECT 1 FROM personal_notification_outbox event
                        WHERE event.task_id=task.id AND event.recipient_id=assignment.user_id
                            AND event.type=? AND event.task_due_at=task.due_at)
                ORDER BY task.id
                """, (row, index) -> new Candidate(row.getLong("id"), row.getLong("team_id"), stage),
                dueDate.atStartOfDay(), dueDate.plusDays(1).atStartOfDay(), stage.notificationType().name());
    }

    Optional<LocalDateTime> lockDeadline(Candidate candidate, LocalDate notificationDate) {
        LocalDate dueDate = candidate.stage().dueDateOn(notificationDate);
        return jdbcTemplate.query("""
                SELECT due_at FROM tasks WHERE id=? AND team_id=?
                    AND status IN ('TODO','IN_PROGRESS','REVISING') AND due_at>=? AND due_at<?
                FOR SHARE
                """, (row, index) -> row.getObject("due_at", LocalDateTime.class), candidate.taskId(),
                candidate.teamId(), dueDate.atStartOfDay(), dueDate.plusDays(1).atStartOfDay())
                .stream().findFirst();
    }

    void enqueueRecipients(Candidate candidate, LocalDateTime dueAt, LocalDateTime now) {
        String event = "task-deadline:" + candidate.taskId() + ":" + dueAt + ":" + candidate.stage().name();
        jdbcTemplate.update("""
                INSERT INTO personal_notification_outbox
                    (recipient_id,type,space_id,team_id,target_id,task_id,dedup_key,task_due_at,created_at,available_at)
                SELECT assignment.user_id,?,team.space_id,task.team_id,task.id,task.id,?,task.due_at,?,?
                """ + CURRENT_ASSIGNEES + """
                WHERE task.id=?
                ORDER BY assignment.user_id
                ON CONFLICT(recipient_id,dedup_key) DO NOTHING
                """, candidate.stage().notificationType().name(), event, now, now, candidate.taskId());
    }

    boolean isDeliveryCurrent(long outboxId, TaskDeadlineStage stage, LocalDate notificationDate) {
        LocalDate dueDate = stage.dueDateOn(notificationDate);
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM personal_notification_outbox event
                    JOIN tasks task ON task.id=event.task_id AND task.team_id=event.team_id
                    JOIN task_assignments assignment ON assignment.task_id=task.id
                        AND assignment.user_id=event.recipient_id
                    JOIN team_memberships member ON member.team_id=task.team_id
                        AND member.user_id=event.recipient_id AND member.status='APPROVED'
                    WHERE event.id=? AND task.status IN ('TODO','IN_PROGRESS','REVISING')
                        AND task.due_at=event.task_due_at AND task.due_at>=? AND task.due_at<?)
                """, Boolean.class, outboxId, dueDate.atStartOfDay(), dueDate.plusDays(1).atStartOfDay()));
    }
}
