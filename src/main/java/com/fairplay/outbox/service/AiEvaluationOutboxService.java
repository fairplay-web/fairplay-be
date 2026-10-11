package com.fairplay.outbox.service;

import com.fairplay.ai.service.AiEvaluationService;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.outbox.entity.AiEvaluationOutboxEvent;
import com.fairplay.outbox.repository.AiEvaluationOutboxRepository;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AiEvaluationOutboxService {
    private final AiEvaluationOutboxRepository outboxRepository;
    private final AiEvaluationService aiEvaluationService;
    private final AiEvaluationProperties properties;

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueApprovedTask(Long approvalId, Long taskId, OffsetDateTime now) {
        if (!properties.enabled()) return;
        aiEvaluationService.reserve(approvalId, taskId, now);
        outboxRepository.saveAndFlush(new AiEvaluationOutboxEvent(approvalId, now));
    }
}
