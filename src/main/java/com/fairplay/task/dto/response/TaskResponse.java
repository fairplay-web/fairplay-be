package com.fairplay.task.dto.response;

import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import java.time.OffsetDateTime;
import java.util.List;

public record TaskResponse(
        Long id,
        Long teamId,
        String title,
        String description,
        int weight,
        OffsetDateTime startAt,
        OffsetDateTime dueAt,
        TaskStatus status,
        Long version,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        OffsetDateTime lastActivityAt,
        OffsetDateTime completedAt,
        List<TaskAssigneeResponse> assignees,
        CompletionBlockReason completionBlockReason
) {

    public static TaskResponse from(Task task, List<TaskAssigneeResponse> assignees, CompletionBlockReason reason) {
        return new TaskResponse(
                task.getId(),
                task.getTeamId(),
                task.getTitle(),
                task.getDescription(),
                task.getWeight(),
                task.getStartAt(),
                task.getDueAt(),
                task.getStatus(),
                task.getVersion(),
                task.getCreatedAt(),
                task.getUpdatedAt(),
                task.getLastActivityAt(),
                task.getCompletedAt(),
                assignees,
                reason
        );
    }
}
