package com.fairplay.space.dto.response;

import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.entity.TeamBuildingStatus;
import java.time.OffsetDateTime;

public record MySpaceSummaryResponse(
        Long spaceId,
        String name,
        String description,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        OffsetDateTime teamBuildingOpensAt,
        OffsetDateTime teamBuildingClosesAt,
        TeamBuildingStatus teamBuildingStatus,
        OffsetDateTime membershipLockedAt,
        Long version,
        SpaceMemberRole role,
        OffsetDateTime joinedAt
) {
    public static MySpaceSummaryResponse from(Space space, SpaceMembership membership, OffsetDateTime now) {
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
