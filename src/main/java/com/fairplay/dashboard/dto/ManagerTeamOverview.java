package com.fairplay.dashboard.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fairplay.dashboard.repository.ManagerDashboardRepository.TeamTotals;
import com.fairplay.report.entity.ReportStatus;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record ManagerTeamOverview(
        Long teamId,
        String teamName,
        UUID leaderId,
        String leaderName,
        int approvedMemberCount,
        boolean hasMinimumMembers,
        int pendingApplications,
        int totalTaskCount,
        int todoTaskCount,
        int inProgressTaskCount,
        int revisingTaskCount,
        int doneTaskCount,
        BigDecimal completionRate,
        int overdueTaskCount,
        int staleTaskCount,
        int deliverableCount,
        Long reportId,
        ReportStatus reportStatus,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<ManagerMemberOverview> members
) {
    public static ManagerTeamOverview from(TeamTotals totals, BigDecimal completionRate,
            boolean hasMinimumMembers, List<ManagerMemberOverview> members) {
        return new ManagerTeamOverview(totals.getTeamId(), totals.getTeamName(), totals.getLeaderId(),
                totals.getLeaderName(), totals.getApprovedMemberCount(), hasMinimumMembers,
                totals.getPendingApplications(), totals.getTotalTaskCount(), totals.getTodoTaskCount(),
                totals.getInProgressTaskCount(), totals.getRevisingTaskCount(), totals.getDoneTaskCount(),
                completionRate, totals.getOverdueTaskCount(), totals.getStaleTaskCount(), totals.getDeliverableCount(),
                totals.getReportId(), totals.getReportStatus(), members);
    }
}
