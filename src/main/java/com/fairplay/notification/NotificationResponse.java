package com.fairplay.notification;

import com.fairplay.notification.NotificationRepository.NotificationRow;
import java.time.LocalDateTime;

public record NotificationResponse(long id, NotificationType type, String title, String message,
        Long spaceId, Long teamId, Target target, boolean accessible, LocalDateTime createdAt,
        LocalDateTime readAt) {
    public static NotificationResponse from(NotificationRow row) {
        boolean accessible = row.accessible();
        NotificationType type = row.type();
        return new NotificationResponse(row.id(), accessible ? type : null,
                accessible ? type.title() : "더 이상 접근할 수 없는 항목입니다",
                accessible ? row.message() : null, accessible ? row.spaceId() : null, accessible ? row.teamId() : null,
                accessible ? new Target(type.targetType(), row.targetId(),
                        type == NotificationType.TASK_COMMENT_CREATED ? row.taskId() : null) : null,
                accessible, row.createdAt(), row.readAt());
    }

    public record Target(String type, long id, Long taskId) { }
}
