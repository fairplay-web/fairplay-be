package com.fairplay.space.dto.response;

import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.entity.TeamBuildingStatus;
import java.time.LocalDateTime;

public record MySpaceSummaryResponse(
        Long id,
        String name,
        String description,
        LocalDateTime startAt,
        LocalDateTime endAt,
        LocalDateTime teamBuildingOpensAt,
        LocalDateTime teamBuildingClosesAt,
        TeamBuildingStatus teamBuildingStatus,
        LocalDateTime membershipLockedAt,
        Long version,
        SpaceMemberRole myRole,
        LocalDateTime joinedAt
) {
    public static MySpaceSummaryResponse from(Space space, SpaceMembership membership, LocalDateTime now) {
        return new MySpaceSummaryResponse(
                space.getId(),
                space.getName(),
                space.getDescription(),
                space.getStartAt(),
                space.getEndAt(),
                space.getTeamBuildingOpensAt(),
                space.getTeamBuildingClosesAt(),
                space.teamBuildingStatus(now),
                space.getMembershipLockedAt(),
                space.getVersion(),
                membership.getRole(),
                membership.getJoinedAt()
        );
    }
}
