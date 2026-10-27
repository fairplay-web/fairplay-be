package com.fairplay.notification;

import com.fairplay.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class NotificationException extends ApiException {
    private NotificationException() {
        super(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND", "알림을 찾을 수 없습니다.");
    }

    public static NotificationException notFound() { return new NotificationException(); }
}
