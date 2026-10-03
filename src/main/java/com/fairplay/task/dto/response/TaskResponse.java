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
        OffsetDateTime dueAt,
        TaskStatus status,
        Long version,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        List<TaskAssigneeResponse> assignees
) {

    public static TaskResponse from(Task task, List<TaskAssigneeResponse> assignees) {
        return new TaskResponse(
                task.getId(),
                task.getTeamId(),
                task.getTitle(),
                task.getDescription(),
                task.getWeight(),
                task.getDueAt(),
                task.getStatus(),
                task.getVersion(),
                task.getCreatedAt(),
                task.getUpdatedAt(),
                assignees
        );
    }
}
