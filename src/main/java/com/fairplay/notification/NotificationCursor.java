package com.fairplay.notification;

import com.fairplay.common.api.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class NotificationCursor {
    private final JdbcTemplate jdbc;

    public record Position(LocalDateTime createdAt, long id) { }

    public String encode(UUID userId, NotificationFilter filter, boolean accessibleOnly, NotificationResponse last) {
        String payload = "1|" + userId + "|" + filter + "|" + accessibleOnly + "|" + last.createdAt() + "|" + last.id();
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(bytes));
    }

    public Position decode(String cursor, UUID userId, NotificationFilter filter, boolean accessibleOnly) {
        if (cursor == null) return null;
        if (cursor.isBlank() || cursor.length() > 1024) throw ApiException.invalidRequest();
        try {
            String[] parts = cursor.split("\\.", -1);
            if (parts.length != 2) throw ApiException.invalidRequest();
            byte[] payload = Base64.getUrlDecoder().decode(parts[0]);
            if (!MessageDigest.isEqual(sign(payload), Base64.getUrlDecoder().decode(parts[1]))) throw ApiException.invalidRequest();
            String[] fields = new String(payload, StandardCharsets.UTF_8).split("\\|", -1);
            if (fields.length != 6 || !fields[0].equals("1") || !fields[1].equals(userId.toString())
                    || !fields[2].equals(filter.name()) || !fields[3].equals(Boolean.toString(accessibleOnly))) {
                throw ApiException.invalidRequest();
            }
            long id = Long.parseLong(fields[5]);
            if (id < 1) throw ApiException.invalidRequest();
            return new Position(LocalDateTime.parse(fields[4]), id);
        } catch (IllegalArgumentException | java.time.DateTimeException exception) {
            throw ApiException.invalidRequest();
        }
    }

    private byte[] sign(byte[] payload) {
        byte[] secret = jdbc.queryForObject("SELECT secret FROM personal_notification_cursor_key WHERE id=1", byte[].class);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(payload);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("알림 커서 서명을 처리할 수 없습니다.", exception);
        }
    }
}
