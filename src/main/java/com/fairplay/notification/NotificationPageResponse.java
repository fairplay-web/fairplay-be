package com.fairplay.notification;

import java.util.List;

public record NotificationPageResponse(List<NotificationResponse> items, String nextCursor) {
}
