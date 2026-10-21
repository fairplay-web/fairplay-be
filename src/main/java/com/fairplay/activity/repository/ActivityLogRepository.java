package com.fairplay.activity.repository;

import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ActivityLogRepository {
    private final JdbcTemplate jdbcTemplate;

    public void insert(UUID actorId, String action, String targetType, Long targetId,
                       String beforeJson, String afterJson, LocalDateTime occurredAt) {
        jdbcTemplate.update("""
                INSERT INTO activity_logs (actor_id, action, target_type, target_id,
                                           before_json, after_json, created_at)
                VALUES (?, ?, ?, ?, CAST(? AS JSONB), CAST(? AS JSONB), ?)
                """, actorId, action, targetType, targetId, beforeJson, afterJson, occurredAt);
    }
}
