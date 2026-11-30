package com.fairplay.notification;

import com.fairplay.common.api.ApiException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NotificationService {
    private final NotificationRepository notificationRepository;
    private final NotificationCursor notificationCursor;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public NotificationPageResponse list(UUID userId, NotificationFilter filter, boolean accessibleOnly, int size, String cursor) {
        if (size < 1 || size > 100 || filter == null) throw ApiException.invalidRequest();
        boolean effectiveAccessibleOnly = accessibleOnly || filter == NotificationFilter.UNREAD;
        var position = notificationCursor.decode(cursor, userId, filter, effectiveAccessibleOnly);
        var found = notificationRepository.findRows(userId, filter, effectiveAccessibleOnly, position, size + 1);
        boolean hasNextPage = found.size() > size;
        List<NotificationResponse> items = found.subList(0, Math.min(found.size(), size)).stream()
                .map(NotificationResponse::from).toList();
        return new NotificationPageResponse(items, hasNextPage
                ? notificationCursor.encode(userId, filter, effectiveAccessibleOnly, items.getLast()) : null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public long unreadCount(UUID userId) { return notificationRepository.unreadCount(userId); }

    @Transactional
    public void read(UUID userId, long id) {
        if (id < 1) throw ApiException.invalidRequest();
        if (!notificationRepository.read(userId, id, LocalDateTime.now(clock))) throw NotificationException.notFound();
    }

    @Transactional
    public void readAll(UUID userId) { notificationRepository.readAll(userId, LocalDateTime.now(clock)); }
}
