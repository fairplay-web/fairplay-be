package com.fairplay.activity.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ActivityLogService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(UUID actorId, String action, String targetType, Long targetId,
                       Map<String, ?> before, Map<String, ?> after, OffsetDateTime now) {
        try {
            jdbc.update("""
                    INSERT INTO activity_logs (actor_id, action, target_type, target_id,
                                               before_json, after_json, created_at)
                    VALUES (?, ?, ?, ?, CAST(? AS JSONB), CAST(? AS JSONB), ?)
                    """, actorId, action, targetType, targetId,
                    mapper.writeValueAsString(before), mapper.writeValueAsString(after), now);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("감사 기록을 직렬화할 수 없습니다.", exception);
        }
    }
}
