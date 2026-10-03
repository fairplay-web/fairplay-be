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
    public static MySpaceSummaryResponse from(Space s, SpaceMembership m, OffsetDateTime now) {
        return new MySpaceSummaryResponse(
                s.getId(),
                s.getName(),
                s.getDescription(),
                s.getStartAt(),
                s.getEndAt(),
                s.getTeamBuildingOpensAt(),
                s.getTeamBuildingClosesAt(),
                s.teamBuildingStatus(now),
                s.getMembershipLockedAt(),
                s.getVersion(),
                m.getRole(),
                m.getJoinedAt()
        );
    }
}
