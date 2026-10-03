package com.fairplay.team.dto.response;

import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import java.time.OffsetDateTime;
import java.util.UUID;

public record TeamApplicationSummaryResponse(
        Long id, Long teamId, UUID userId, TeamMembershipStatus status, OffsetDateTime requestedAt,
        OffsetDateTime decidedAt, String name, boolean canApprove
) {
    public static TeamApplicationSummaryResponse from(TeamMembership m, String name, boolean canApprove) {
        return new TeamApplicationSummaryResponse(m.getId(), m.getTeamId(), m.getUserId(), m.getStatus(),
                m.getRequestedAt(), m.getDecidedAt(), name, canApprove);
    }
}
