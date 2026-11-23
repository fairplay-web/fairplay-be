package com.fairplay.notification;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.Optional;

enum TaskDeadlineStage {
    THREE_DAYS_BEFORE(NotificationType.TASK_DEADLINE_IN_THREE_DAYS, 3),
    DAY_BEFORE(NotificationType.TASK_DEADLINE_TOMORROW, 1),
    DUE_DATE(NotificationType.TASK_DUE_TODAY, 0);

    private final NotificationType notificationType;
    private final int daysBefore;

    TaskDeadlineStage(NotificationType notificationType, int daysBefore) {
        this.notificationType = notificationType;
        this.daysBefore = daysBefore;
    }

    NotificationType notificationType() { return notificationType; }

    LocalDate dueDateOn(LocalDate notificationDate) {
        return notificationDate.plusDays(daysBefore);
    }

    static Optional<TaskDeadlineStage> forType(NotificationType notificationType) {
        return Arrays.stream(values()).filter(stage -> stage.notificationType == notificationType).findFirst();
    }
}
