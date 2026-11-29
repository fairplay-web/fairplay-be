package com.fairplay.notification;

import com.fairplay.notification.NotificationOutboxRepository.Candidate;
import com.fairplay.team.service.TeamLifecycleGuard;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class NotificationOutboxDeliveryService {
    private final NotificationOutboxRepository notificationOutboxRepository;
    private final NotificationReminderRepository notificationReminderRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final TaskDeadlineNotificationRepository taskDeadlineNotificationRepository;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<Candidate> pending() {
        return notificationOutboxRepository.findPending(LocalDateTime.now(clock));
    }

    @Transactional
    public void deliver(Candidate candidate) {
        // Follow business locks before the outbox lock so deletion never waits in the opposite order.
        if (candidate.type().targetType().equals("EVALUATION_ROUND")) {
            notificationOutboxRepository.lockRound(candidate.targetId());
        } else {
            teamLifecycleGuard.acquireSharedTeamLock(candidate.teamId());
            if (candidate.taskId() != null) notificationOutboxRepository.lockTask(candidate.taskId());
            if (candidate.type() == NotificationType.TASK_COMMENT_CREATED) notificationOutboxRepository.lockComment(candidate.targetId());
            if (candidate.type() == NotificationType.CONTRIBUTION_REPORT_PUBLISHED) notificationOutboxRepository.lockReport(candidate.targetId());
            if (candidate.type().targetType().equals("TEAM_APPLICATION")) notificationOutboxRepository.lockApplication(candidate.targetId());
        }
        if (!notificationOutboxRepository.acquirePendingLock(candidate.id(), LocalDateTime.now(clock))) return;
        boolean accessible = notificationOutboxRepository.isAccessible(candidate.id());
        if (!accessible || !reminderStillDue(candidate)) {
            notificationOutboxRepository.cancel(candidate.id());
            return;
        }
        notificationOutboxRepository.deliver(candidate.id(), LocalDateTime.now(clock));
    }

    @Transactional
    public void defer(long id) {
        notificationOutboxRepository.defer(id, LocalDateTime.now(clock).plusSeconds(30));
    }

    private boolean reminderStillDue(Candidate candidate) {
        var taskDeadlineStage = TaskDeadlineStage.forType(candidate.type());
        if (taskDeadlineStage.isPresent()) {
            return taskDeadlineNotificationRepository.isDeliveryCurrent(candidate.id(), taskDeadlineStage.get(),
                    LocalDateTime.now(clock).toLocalDate());
        }
        if (candidate.type() != NotificationType.EVALUATION_DEADLINE_APPROACHING) return true;
        return notificationReminderRepository.isDeliveryCurrent(candidate.id(), LocalDateTime.now(clock));
    }
}
