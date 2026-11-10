package com.fairplay.notification;

import com.fairplay.common.api.ApiException;
import com.fairplay.common.api.SignedCursor;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class NotificationCursor {
    private static final int MAX_CURSOR_LENGTH = 1024;

    private final SignedCursor signedCursor;

    public record Position(LocalDateTime createdAt, long id) { }

    public String encode(UUID userId, NotificationFilter filter, boolean accessibleOnly, NotificationResponse last) {
        String payload = "1|" + userId + "|" + filter + "|" + accessibleOnly + "|" + last.createdAt() + "|" + last.id();
        return signedCursor.encode(payload);
    }

    public Position decode(String cursor, UUID userId, NotificationFilter filter, boolean accessibleOnly) {
        if (cursor == null) return null;
        String[] fields = signedCursor.verifyAndDecode(cursor, MAX_CURSOR_LENGTH).split("\\|", -1);
        try {
            if (fields.length != 6 || !fields[0].equals("1") || !fields[1].equals(userId.toString())
                    || !fields[2].equals(filter.name()) || !fields[3].equals(Boolean.toString(accessibleOnly))) {
                throw ApiException.invalidRequest();
            }
            long id = Long.parseLong(fields[5]);
            if (id < 1) throw ApiException.invalidRequest();
            return new Position(LocalDateTime.parse(fields[4]), id);
        } catch (IllegalArgumentException | DateTimeException exception) {
            throw ApiException.invalidRequest();
        }
    }
}
