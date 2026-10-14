package com.fairplay.dashboard.dto;

import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import java.util.List;

public record RoundSubmissionAggregate(
        Long roundId,
        EvaluationRoundType type,
        EvaluationRoundStatus status,
        int requiredCount,
        int submittedCount,
        int missingCount,
        List<TeamSubmissionAggregate> teams
) {
    public record TeamSubmissionAggregate(Long teamId, int requiredCount, int submittedCount, int missingCount) {}
}
