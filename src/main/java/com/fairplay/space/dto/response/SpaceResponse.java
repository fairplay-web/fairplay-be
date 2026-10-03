package com.fairplay.space.dto.response;

import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.TeamBuildingStatus;
import java.time.OffsetDateTime;

public record SpaceResponse(
        Long id,
        String name,
        String description,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        OffsetDateTime teamBuildingOpensAt,
        OffsetDateTime teamBuildingClosesAt,
        TeamBuildingStatus teamBuildingStatus,
        OffsetDateTime membershipLockedAt,
        Long version,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
    public static SpaceResponse from(Space s, OffsetDateTime now) {
        return new SpaceResponse(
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
                s.getCreatedAt(),
                s.getUpdatedAt()
        );
    }
}
