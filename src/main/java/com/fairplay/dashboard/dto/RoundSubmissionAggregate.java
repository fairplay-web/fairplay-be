package com.fairplay.dashboard.dto;

import com.fairplay.dashboard.repository.ManagerDashboardRepository.RoundTeamTotals;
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
    public static RoundSubmissionAggregate from(RoundTeamTotals round, int requiredCount, int submittedCount,
            List<TeamSubmissionAggregate> teams) {
        return new RoundSubmissionAggregate(round.getRoundId(), round.getType(), round.getStatus(),
                requiredCount, submittedCount, requiredCount - submittedCount, teams);
    }

    public record TeamSubmissionAggregate(Long teamId, int requiredCount, int submittedCount, int missingCount) {
        public static TeamSubmissionAggregate from(RoundTeamTotals totals) {
            return new TeamSubmissionAggregate(totals.getTeamId(), totals.getRequiredCount(),
                    totals.getSubmittedCount(), totals.getRequiredCount() - totals.getSubmittedCount());
        }
    }
}
