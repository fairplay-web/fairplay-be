package com.fairplay.briefing.service;

import com.fairplay.briefing.dto.BriefingEventType;
import com.fairplay.briefing.repository.BriefingRepository.Event;
import com.fairplay.task.entity.TaskStatus;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class BriefingEventCollector {
    public record Change(
            String id,
            String targetType,
            long targetId,
            String title,
            TaskStatus status,
            LocalDateTime dueAt,
            List<Event> events) {
        public boolean has(BriefingEventType type) {
            return events.stream().anyMatch(event -> event.type() == type);
        }

        public long lastPosition() {
            return events.getLast().position();
        }

        public LocalDateTime occurredAt() {
            return events.getLast().occurredAt();
        }

        public long newCommentCount() {
            return events.stream()
                    .filter(event -> event.type() == BriefingEventType.TASK_COMMENT_CREATED)
                    .map(Event::commentId)
                    .distinct()
                    .count();
        }

        public boolean newlyAssignedTo(UUID userId) {
            String id = userId.toString();
            return events.stream()
                    .filter(
                            event ->
                                    event.type() == BriefingEventType.TASK_ASSIGNEES_CHANGED
                                            || event.type() == BriefingEventType.TASK_CREATED)
                    .anyMatch(
                            event ->
                                    containsUser(event.data().path("assigneeIds"), id)
                                            && !containsUser(
                                                    event.data().path("previousAssigneeIds"), id));
        }

        private boolean containsUser(JsonNode users, String userId) {
            for (var user : users) if (user.asString().equals(userId)) return true;
            return false;
        }
    }

    public List<Change> collect(List<Event> events) {
        Map<String, List<Event>> eventsByTarget = new LinkedHashMap<>();
        for (Event event : events) {
            String key = event.targetType().toLowerCase(Locale.ROOT) + "-" + event.targetId();
            eventsByTarget.computeIfAbsent(key, ignored -> new ArrayList<>()).add(event);
        }
        return eventsByTarget.entrySet().stream()
                .map(
                        entry -> {
                            var latest = entry.getValue().getLast();
                            return new Change(
                                    entry.getKey(),
                                    latest.targetType(),
                                    latest.targetId(),
                                    latest.title(),
                                    latest.currentStatus(),
                                    latest.dueAt(),
                                    List.copyOf(entry.getValue()));
                        })
                .toList();
    }
}
