package com.fairplay.space.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.OffsetDateTime;

public record UpdateTeamBuildingPeriodRequest(
        @NotNull OffsetDateTime teamBuildingOpensAt,
        @NotNull OffsetDateTime teamBuildingClosesAt,
        @NotNull @PositiveOrZero Long expectedVersion
) {
}
