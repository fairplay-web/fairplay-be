package com.fairplay.dashboard.dto;

import com.fairplay.dashboard.repository.ManagerDashboardRepository.MemberTotals;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

public record ManagerMemberOverview(
        UUID userId,
        String name,
        int assignedTaskCount,
        int todoTaskCount,
        int inProgressTaskCount,
        int revisingTaskCount,
        int doneTaskCount,
        int overdueTaskCount,
        BigDecimal completedWorkWeight,
        int missingContributionDescriptionCount
) {
    public static ManagerMemberOverview from(MemberTotals totals) {
        return new ManagerMemberOverview(totals.getUserId(), totals.getName(), totals.getAssignedTaskCount(),
                totals.getTodoTaskCount(), totals.getInProgressTaskCount(), totals.getRevisingTaskCount(),
                totals.getDoneTaskCount(), totals.getOverdueTaskCount(),
                totals.getCompletedWorkWeight().setScale(2, RoundingMode.HALF_UP),
                totals.getMissingContributionDescriptionCount());
    }
}
