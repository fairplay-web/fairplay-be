package com.fairplay.team.dto.response;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record MyWorkSummaryResponse(
        Long teamId,
        OffsetDateTime asOf,
        BigDecimal teamTotalWeight,
        BigDecimal teamDoneWeight,
        BigDecimal myAssignedWeight,
        BigDecimal myDoneWeight,
        BigDecimal teamProgressRate,
        BigDecimal myAssignedShare,
        BigDecimal myCompletedContributionRate,
        BigDecimal myTaskCompletionRate,
        int myPendingApprovalCount,
        int myOverdueTaskCount
) {}
