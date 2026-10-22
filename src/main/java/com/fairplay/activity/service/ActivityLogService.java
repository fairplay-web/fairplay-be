package com.fairplay.activity.service;

import com.fairplay.activity.repository.ActivityLogRepository;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class ActivityLogService {
    private final ActivityLogRepository activityLogRepository;
    private final JsonMapper objectMapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(UUID actorId, String action, String targetType, Long targetId,
                       Map<String, ?> beforeSnapshot, Map<String, ?> afterSnapshot, LocalDateTime occurredAt) {
        String beforeJson = serializeSnapshot(beforeSnapshot);
        String afterJson = serializeSnapshot(afterSnapshot);
        activityLogRepository.insert(actorId, action, targetType, targetId, beforeJson, afterJson, occurredAt);
    }

    private String serializeSnapshot(Map<String, ?> snapshot) {
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (JacksonException exception) {
            throw new IllegalStateException("감사 기록을 직렬화할 수 없습니다.", exception);
        }
    }
}
