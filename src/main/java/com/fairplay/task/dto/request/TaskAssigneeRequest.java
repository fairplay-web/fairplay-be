package com.fairplay.task.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record TaskAssigneeRequest(
        @NotNull UUID userId,
        @Min(1) @Max(100) int allocationPercent
) {
}
