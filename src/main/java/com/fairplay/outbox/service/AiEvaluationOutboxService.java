package com.fairplay.outbox.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.service.AiEvaluationService;
import com.fairplay.ai.config.AiEvaluationProperties;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AiEvaluationOutboxService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final AiEvaluationService evaluations;
    private final AiEvaluationProperties properties;

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueApprovedTask(Long approvalId, Long taskId, OffsetDateTime now) {
        if (!properties.enabled()) return;
        evaluations.reserve(approvalId, taskId, now);
        try {
            String payload = mapper.writeValueAsString(Map.of("approvalId", approvalId, "taskId", taskId));
            jdbc.update("""
                    INSERT INTO outbox_events (approval_id, idempotency_key, event_type, payload_json, created_at, updated_at, available_at)
                    VALUES (?, ?, 'TASK_APPROVED', CAST(? AS JSONB), ?, ?, ?)
                    """, approvalId, "TASK_APPROVED:" + approvalId, payload, now, now, now);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("AI 평가 예약을 직렬화할 수 없습니다.", exception);
        }
    }
}
