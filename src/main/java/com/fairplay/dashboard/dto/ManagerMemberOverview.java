package com.fairplay.dashboard.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record ManagerMemberOverview(
        UUID userId,
        String name,
        int assignedTaskCount,
        int todoTaskCount,
        int inProgressTaskCount,
        int pendingApprovalCount,
        int doneTaskCount,
        int overdueTaskCount,
        BigDecimal approvedWorkWeight,
        int missingContributionDescriptionCount
) {}
