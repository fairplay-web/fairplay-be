package com.fairplay.space.dto.response;

import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.TeamBuildingStatus;
import java.time.OffsetDateTime;

public record SpaceDetailResponse(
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
        OffsetDateTime updatedAt,
        SpaceMemberRole myRole
) {
    public static SpaceDetailResponse from(Space space, SpaceMemberRole role, OffsetDateTime now) {
        return new SpaceDetailResponse(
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
                space.getCreatedAt(),
                space.getUpdatedAt(),
                role
        );
    }
}
