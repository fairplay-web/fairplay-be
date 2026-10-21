package com.fairplay.evaluation.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.LocalDateTime;

public record UpdateEvaluationRoundRequest(LocalDateTime opensAt, @NotNull LocalDateTime closesAt,
                                          @NotNull @PositiveOrZero Long expectedVersion) { }
