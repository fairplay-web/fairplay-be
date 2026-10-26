package com.fairplay.report.entity;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record ReportSnapshot(LocalDateTime cutoffAt, Long midRoundId, Long finalRoundId,
                             List<CompletedTask> tasks, List<MemberResult> members, ReportWeights weights) {
    public ReportSnapshot {
        tasks = List.copyOf(tasks);
        members = List.copyOf(members);
    }

    public record CompletedTask(Long taskId, LocalDateTime completedAt, int weight,
                               List<Assignment> assignments) {
        public CompletedTask { assignments = List.copyOf(assignments); }
    }

    public record Assignment(UUID userId, int allocationPercent) { }

    public record MemberResult(UUID userId, String name, BigInteger completedWorkUnits,
                               BigInteger midScoreTotal, BigInteger finalScoreTotal,
                               BigDecimal contributionPercent, ContributionDetails details) { }

    public record ContributionDetails(BigDecimal taskRatioPercent, BigDecimal midRatioPercent,
                                      BigDecimal finalRatioPercent, BigDecimal taskContributionPercent,
                                      BigDecimal midContributionPercent, BigDecimal finalContributionPercent,
                                      BigDecimal roundingAdjustmentPercent, BigDecimal totalPercent) { }
}
