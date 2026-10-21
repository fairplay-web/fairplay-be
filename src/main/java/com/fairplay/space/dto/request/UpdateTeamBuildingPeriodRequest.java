package com.fairplay.space.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.LocalDateTime;

public record UpdateTeamBuildingPeriodRequest(
        @NotNull LocalDateTime teamBuildingOpensAt,
        @NotNull LocalDateTime teamBuildingClosesAt,
        @NotNull @PositiveOrZero Long expectedVersion
) {
}
