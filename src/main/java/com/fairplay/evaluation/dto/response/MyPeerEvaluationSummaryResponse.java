package com.fairplay.evaluation.dto.response;

import com.fairplay.evaluation.entity.EvaluationRoundType;
import java.time.LocalDateTime;

public record MyPeerEvaluationSummaryResponse(Long roundId, EvaluationRoundType roundType,
        LocalDateTime opensAt, LocalDateTime closesAt) {
}
