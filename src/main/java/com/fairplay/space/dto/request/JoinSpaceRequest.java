package com.fairplay.space.dto.request;

import jakarta.validation.constraints.NotBlank;

public record JoinSpaceRequest(
        @NotBlank String code
) {
}
