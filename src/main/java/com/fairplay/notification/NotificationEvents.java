package com.fairplay.notification;

import com.fairplay.task.entity.TaskStatus;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class NotificationEvents {
    private final NotificationOutboxRepository notificationOutboxRepository;
    private final Clock clock;

    public void taskChanged(UUID actorId, long teamId, long taskId, Map<UUID, Integer> before,
            Map<UUID, Integer> after, boolean deadlineChanged) {
        UUID eventId = UUID.randomUUID();
        long spaceId = notificationOutboxRepository.findSpaceId(teamId);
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
        long spaceId = notificationOutboxRepository.findSpaceId(teamId);
        for (UUID recipient : assignees) {
            enqueue(event, recipient, actorId, type, spaceId, teamId, taskId, taskId, null);
        }
    }

    public void commentCreated(UUID actorId, long teamId, long taskId, long commentId) {
        String event = UUID.randomUUID().toString();
        long spaceId = notificationOutboxRepository.findSpaceId(teamId);
        for (UUID recipient : notificationOutboxRepository.findTaskAssigneeIds(taskId)) {
            enqueue(event, recipient, actorId, NotificationType.TASK_COMMENT_CREATED, spaceId, teamId, commentId, taskId, null);
        }
    }

    public void applicationDecided(UUID actorId, UUID recipient, long teamId, long applicationId, boolean approved) {
        enqueue(UUID.randomUUID().toString(), recipient, actorId, approved
                ? NotificationType.TEAM_APPLICATION_APPROVED : NotificationType.TEAM_APPLICATION_REJECTED,
                notificationOutboxRepository.findSpaceId(teamId), teamId, applicationId, null, null);
    }

    public void roundOpened(long roundId, long spaceId) {
        String event = "round-opened:" + roundId;
        for (var recipient : notificationOutboxRepository.findRoundRecipients(roundId)) {
            enqueue(event, recipient.userId(), null, NotificationType.EVALUATION_ROUND_OPENED,
                    spaceId, recipient.teamId(), roundId, null, null);
        }
    }

    public void reportPublished(UUID actorId, long teamId, long reportId) {
        String event = UUID.randomUUID().toString();
        long spaceId = notificationOutboxRepository.findSpaceId(teamId);
        for (UUID recipient : notificationOutboxRepository.findApprovedMemberIds(teamId)) {
            enqueue(event, recipient, actorId, NotificationType.CONTRIBUTION_REPORT_PUBLISHED,
                    spaceId, teamId, reportId, null, null);
        }
    }

    public void reminder(UUID recipient, long roundId, long spaceId, long teamId, UUID scheduleId) {
        enqueue("reminder:" + roundId + ":" + scheduleId, recipient, null,
                NotificationType.EVALUATION_DEADLINE_APPROACHING, spaceId, teamId, roundId, null, scheduleId);
    }

    public void cancelTask(long taskId) {
        notificationOutboxRepository.cancelTask(taskId);
    }

    public void cancelComment(long commentId) {
        notificationOutboxRepository.cancelComment(commentId);
    }

    public void cancelTeam(long teamId) {
        notificationOutboxRepository.cancelTeam(teamId);
    }

    private void enqueue(String event, UUID recipient, UUID actor, NotificationType type, long spaceId,
            long teamId, long targetId, Long taskId, UUID scheduleId) {
        if (recipient.equals(actor)) return;
        LocalDateTime now = LocalDateTime.now(clock);
        notificationOutboxRepository.enqueue(event, recipient, actor, type, spaceId, teamId, targetId,
                taskId, scheduleId, now);
    }
}
