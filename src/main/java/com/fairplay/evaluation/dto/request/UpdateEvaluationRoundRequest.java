package com.fairplay.evaluation.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.OffsetDateTime;

public record UpdateEvaluationRoundRequest(OffsetDateTime opensAt, @NotNull OffsetDateTime closesAt,
                                          @NotNull @PositiveOrZero Long expectedVersion) { }
