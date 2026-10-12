package com.fairplay.evaluation.dto.request;

import com.fairplay.evaluation.entity.EvaluationRoundType;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;

public record CreateEvaluationRoundRequest(@NotNull EvaluationRoundType type, @NotNull OffsetDateTime opensAt,
                                          @NotNull OffsetDateTime closesAt) { }
