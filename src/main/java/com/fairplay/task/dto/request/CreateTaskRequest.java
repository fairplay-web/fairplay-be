package com.fairplay.task.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record CreateTaskRequest(
        @NotBlank @Size(max = 100) String title,
        @NotBlank @Size(max = 1000) String description,
        @NotNull Integer weight,
        @NotNull OffsetDateTime startAt,
        @NotNull OffsetDateTime dueAt,
        @NotEmpty List<@NotNull @Valid TaskAssigneeRequest> assignees,
        @NotNull UUID completionReviewerId
) {
}
