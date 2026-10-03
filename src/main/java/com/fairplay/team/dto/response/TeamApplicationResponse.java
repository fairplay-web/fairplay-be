package com.fairplay.team.dto.response;

import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import java.time.OffsetDateTime;
import java.util.UUID;

public record TeamApplicationResponse(
        Long id,
        Long teamId,
        UUID userId,
        TeamMembershipStatus status,
        OffsetDateTime requestedAt,
        OffsetDateTime decidedAt
) {
    public static TeamApplicationResponse from(TeamMembership membership) {
        return new TeamApplicationResponse(
                membership.getId(),
                membership.getTeamId(),
                membership.getUserId(),
                membership.getStatus(),
                membership.getRequestedAt(),
                membership.getDecidedAt()
        );
    }
}
