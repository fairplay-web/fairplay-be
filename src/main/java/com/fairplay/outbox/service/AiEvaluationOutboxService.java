package com.fairplay.outbox.service;

import com.fairplay.ai.service.AiEvaluationService;
import com.fairplay.ai.config.AiEvaluationProperties;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AiEvaluationOutboxService {
    private final JdbcTemplate jdbc;
    private final AiEvaluationService evaluations;
    private final AiEvaluationProperties properties;

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueApprovedTask(Long approvalId, Long taskId, OffsetDateTime now) {
        if (!properties.enabled()) return;
        evaluations.reserve(approvalId, taskId, now);
        jdbc.update("""
                INSERT INTO outbox_events (approval_id, event_type, created_at, updated_at, available_at)
                VALUES (?, 'TASK_APPROVED', ?, ?, ?)
                """, approvalId, now, now, now);
    }
}
