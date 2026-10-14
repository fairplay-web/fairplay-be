package com.fairplay.dashboard.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record ManagerDashboardResponse(
        Long spaceId,
        String spaceName,
        Long teamId,
        OffsetDateTime asOf,
        int totalTeamCount,
        int unassignedCount,
        int pendingApplications,
        int overdueTaskCount,
        int staleTaskCount,
        int pendingApprovalCount,
        List<ManagerTeamOverview> teams,
        List<RoundSubmissionAggregate> missingPeerSubmissions
) {}
