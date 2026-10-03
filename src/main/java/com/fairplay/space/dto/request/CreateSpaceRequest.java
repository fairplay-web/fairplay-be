package com.fairplay.space.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

public record CreateSpaceRequest(
        @NotBlank @Size(max = 100) String name,
        @Size(max = 500) String description,
        @NotNull OffsetDateTime startAt,
        @NotNull OffsetDateTime endAt,
        OffsetDateTime teamBuildingOpensAt,
        OffsetDateTime teamBuildingClosesAt
) {
}
