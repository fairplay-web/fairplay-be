package com.fairplay.report.entity;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ReportSnapshot(OffsetDateTime cutoffAt, Long midRoundId, Long finalRoundId,
                             List<ApprovedTask> tasks, List<MemberResult> members) {
    public ReportSnapshot {
        tasks = List.copyOf(tasks);
        members = List.copyOf(members);
    }

    public record ApprovedTask(Long taskId, Long approvalId, OffsetDateTime approvedAt, int weight,
                               List<Assignment> assignments) {
        public ApprovedTask { assignments = List.copyOf(assignments); }
    }

    public record Assignment(UUID userId, int allocationPercent) { }

    public record MemberResult(UUID userId, String name, BigInteger approvedWorkUnits,
                               BigInteger midScoreTotal, BigInteger finalScoreTotal,
                               BigDecimal contributionPercent, ContributionDetails details) { }

    public record ContributionDetails(BigDecimal taskRatioPercent, BigDecimal midRatioPercent,
                                      BigDecimal finalRatioPercent, BigDecimal taskContributionPercent,
                                      BigDecimal midContributionPercent, BigDecimal finalContributionPercent,
                                      BigDecimal roundingAdjustmentPercent, BigDecimal totalPercent) { }
}
