package com.fairplay.space.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record JoinSpaceRequest(
        @NotNull @Pattern(regexp = "[0-9A-F]{8}") String code
) {
}
