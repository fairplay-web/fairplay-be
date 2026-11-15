package com.fairplay.notification;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class NotificationRepository {
    private static final String PROJECTION = NotificationQuery.projection("personal_notifications");
    private final JdbcTemplate jdbcTemplate;

    public List<NotificationResponse> find(UUID userId, NotificationFilter filter, boolean accessibleOnly,
            NotificationCursor.Position cursor, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM (" + PROJECTION + ") item WHERE recipient_id=?");
        List<Object> arguments = new ArrayList<>(List.of(userId));
        if (filter == NotificationFilter.UNREAD) sql.append(" AND read_at IS NULL");
        if (accessibleOnly) sql.append(" AND accessible IS TRUE");
        if (cursor != null) {
            sql.append(" AND (created_at,id) < (?,?)");
            arguments.add(cursor.createdAt());
            arguments.add(cursor.id());
        }
        sql.append(" ORDER BY created_at DESC,id DESC LIMIT ?");
        arguments.add(limit);
        return jdbcTemplate.query(sql.toString(), NotificationRepository::response, arguments.toArray());
    }

    public long unreadCount(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM (" + PROJECTION
                + ") item WHERE recipient_id=? AND accessible IS TRUE AND read_at IS NULL", Long.class, userId);
    }

    public boolean read(UUID userId, long id, LocalDateTime now) {
        int changed = jdbcTemplate.update("UPDATE personal_notifications SET read_at=? WHERE id=? AND recipient_id=? AND read_at IS NULL",
                now, id, userId);
        return changed == 1 || Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM personal_notifications WHERE id=? AND recipient_id=?)",
                Boolean.class, id, userId));
    }

    public void readAll(UUID userId, LocalDateTime now) {
        // One statement snapshot excludes rows which commit later, even if they reserved an earlier identity value.
        jdbcTemplate.update("WITH eligible AS MATERIALIZED (SELECT id FROM (" + PROJECTION + """
                ) item WHERE recipient_id=? AND accessible IS TRUE AND read_at IS NULL)
                UPDATE personal_notifications notification SET read_at=? FROM eligible
                WHERE notification.id=eligible.id AND notification.recipient_id=? AND notification.read_at IS NULL
                """, userId, now, userId);
    }

    private static NotificationResponse response(ResultSet row, int index) throws SQLException {
        boolean accessible = row.getBoolean("accessible");
        NotificationType type = NotificationType.valueOf(row.getString("type"));
        return new NotificationResponse(row.getLong("id"), accessible ? type : null,
                accessible ? type.title() : "더 이상 접근할 수 없는 항목입니다",
                accessible ? row.getString("message") : null,
                accessible ? row.getObject("space_id", Long.class) : null,
                accessible ? row.getObject("team_id", Long.class) : null,
                accessible ? new NotificationResponse.Target(type.targetType(), row.getLong("target_id"),
                        type == NotificationType.TASK_COMMENT_CREATED ? row.getObject("task_id", Long.class) : null) : null,
                accessible, row.getObject("created_at", LocalDateTime.class), row.getObject("read_at", LocalDateTime.class));
    }
}
