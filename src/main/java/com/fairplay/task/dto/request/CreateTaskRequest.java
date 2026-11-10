package com.fairplay.task.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;
import tools.jackson.databind.annotation.JsonDeserialize;

public record CreateTaskRequest(
        @NotBlank @Size(max = 100) String title,
        @NotBlank @Size(max = 1000) String description,
        @NotNull @JsonDeserialize(using = EstimatedMinutesDeserializer.class) Integer estimatedMinutes,
        @NotNull LocalDateTime startAt,
        @NotNull LocalDateTime dueAt,
        @NotEmpty List<@NotNull @Valid TaskAssigneeRequest> assignees
) {
}
