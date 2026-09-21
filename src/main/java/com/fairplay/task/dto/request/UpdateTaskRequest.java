package com.fairplay.task.dto.request;

import com.fairplay.task.entity.TaskStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;

public record UpdateTaskRequest(
        @NotBlank @Size(max = 100) String title,
        @NotBlank @Size(max = 1000) String description,
        Integer weight,
        LocalDateTime dueAt,
        TaskStatus status,
        @Size(min = 1) List<@Valid TaskAssigneeRequest> assignees
) {

    public boolean hasNoChanges() {
        return title == null && description == null && weight == null && dueAt == null
                && status == null && assignees == null;
    }
}
