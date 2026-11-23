package com.fairplay.notification;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class NotificationWorker {
    private final NotificationOutboxDeliveryService notificationOutboxDeliveryService;
    private final NotificationReminderService notificationReminderService;
    private final TaskDeadlineNotificationService taskDeadlineNotificationService;

    @Scheduled(fixedDelayString = "${app.notifications.delivery-delay:1000}")
    public void deliverPending() {
        for (var candidate : notificationOutboxDeliveryService.pending()) {
            try {
                notificationOutboxDeliveryService.deliver(candidate);
            } catch (RuntimeException exception) {
                notificationOutboxDeliveryService.defer(candidate.id());
                log.warn("개인 알림 전달 실패: outboxId={}", candidate.id(), exception);
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.notifications.reminder-delay:30000}")
    public void enqueueReminders() {
        for (long roundId : notificationReminderService.candidates()) {
            try {
                notificationReminderService.enqueue(roundId);
            } catch (RuntimeException exception) {
                log.warn("평가 알림 예약 실패: roundId={}", roundId, exception);
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.notifications.task-deadline-delay:30000}")
    public void enqueueTaskDeadlineReminders() {
        for (var candidate : taskDeadlineNotificationService.candidates()) {
            try {
                taskDeadlineNotificationService.enqueue(candidate);
            } catch (RuntimeException exception) {
                log.warn("작업 마감 알림 예약 실패: taskId={}", candidate.taskId(), exception);
            }
        }
    }
}
