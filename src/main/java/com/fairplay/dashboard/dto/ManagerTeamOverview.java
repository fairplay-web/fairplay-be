package com.fairplay.dashboard.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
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
        int pendingApprovalCount,
        int doneTaskCount,
        BigDecimal completionRate,
        int overdueTaskCount,
        int staleTaskCount,
        int deliverableCount,
        Long reportId,
        ReportStatus reportStatus,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<ManagerMemberOverview> members
) {}
