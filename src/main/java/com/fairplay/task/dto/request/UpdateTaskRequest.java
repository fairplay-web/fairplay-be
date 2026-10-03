package com.fairplay.task.dto.request;

import com.fairplay.task.entity.TaskStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;

public record UpdateTaskRequest(
        @Pattern(regexp = "(?s).*\\S.*") @Size(max = 100) String title,
        @Pattern(regexp = "(?s).*\\S.*") @Size(max = 1000) String description,
        Integer weight,
        OffsetDateTime dueAt,
        TaskStatus status,
        @Size(min = 1) List<@NotNull @Valid TaskAssigneeRequest> assignees
) {

    public boolean hasNoChanges() {
        return title == null && description == null && weight == null && dueAt == null
                && status == null && assignees == null;
    }
}
