package com.fairplay.space.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record CreateSpaceJoinCodeRequest(
        @NotNull @Min(1) @Max(10080) Long expirationMinutes
) {
}
