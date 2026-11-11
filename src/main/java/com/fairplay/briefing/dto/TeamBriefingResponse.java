package com.fairplay.briefing.dto;

import com.fairplay.task.entity.TaskStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record TeamBriefingResponse(
        long teamId,
        LocalDateTime asOf,
        boolean hasUpdates,
        LocalDateTime lastReadAt,
        String headline,
        int totalEventCount,
        List<Item> highlights,
        List<Item> items,
        int additionalCount,
        UUID ackToken) {
    public enum Priority {
        ATTENTION,
        NORMAL
    }

    public record Item(
            String id,
            String type,
            Priority priority,
            String title,
            String changeDescription,
            String description,
            String targetType,
            long targetId,
            TaskStatus status,
            LocalDateTime dueAt,
            LocalDateTime occurredAt) {}
}
