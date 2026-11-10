package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.task.entity.TaskStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record AssistantWorkResponse(LocalDateTime asOf, View view, Scope scope, Long teamId,
                                    long totalCount, List<Item> items) {
    public enum Filter { OVERDUE, DUE_SOON, INCOMPLETE }
    public record Assignee(UUID userId, String name, int allocationPercent) {}
    public record Item(long taskId, long teamId, String teamName, String title, TaskStatus status,
                       List<Assignee> assignees, LocalDateTime dueAt, List<String> workRestrictionReasons) {}
}
