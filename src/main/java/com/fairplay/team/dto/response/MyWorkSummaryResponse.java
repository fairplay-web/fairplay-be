package com.fairplay.team.dto.response;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record MyWorkSummaryResponse(
        Long teamId,
        LocalDateTime asOf,
        BigDecimal teamTotalWeight,
        BigDecimal teamDoneWeight,
        BigDecimal myAssignedWeight,
        BigDecimal myDoneWeight,
        BigDecimal teamProgressRate,
        BigDecimal myAssignedShare,
        BigDecimal myCompletedContributionRate,
        BigDecimal myTaskCompletionRate,
        int myOverdueTaskCount
) {}
