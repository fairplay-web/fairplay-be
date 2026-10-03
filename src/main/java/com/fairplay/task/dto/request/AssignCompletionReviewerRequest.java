package com.fairplay.task.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.UUID;

public record AssignCompletionReviewerRequest(
        @NotNull UUID reviewerId,
        @NotNull @PositiveOrZero Long expectedVersion
) {
}
