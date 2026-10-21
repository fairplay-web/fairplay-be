package com.fairplay.evaluation.dto.request;

import com.fairplay.evaluation.entity.EvaluationRoundType;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;

public record CreateEvaluationRoundRequest(@NotNull EvaluationRoundType type, @NotNull LocalDateTime opensAt,
                                          @NotNull LocalDateTime closesAt) { }
