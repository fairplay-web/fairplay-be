package com.fairplay.dashboard.dto;

import java.time.LocalDateTime;
import java.util.List;

public record ManagerDashboardResponse(
        Long spaceId,
        String spaceName,
        Long teamId,
        LocalDateTime asOf,
        int totalTeamCount,
        int unassignedCount,
        int pendingApplications,
        int overdueTaskCount,
        int staleTaskCount,
        List<ManagerTeamOverview> teams,
        List<RoundSubmissionAggregate> missingPeerSubmissions
) {}
