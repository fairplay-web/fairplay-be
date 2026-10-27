package com.fairplay.notification;

import java.time.LocalDateTime;

public record NotificationResponse(long id, NotificationType type, String title, String message,
        Long spaceId, Long teamId, Target target, boolean accessible, LocalDateTime createdAt,
        LocalDateTime readAt) {
    public record Target(String type, long id, Long taskId) { }
}
