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
    public static SpaceDetailResponse from(Space s, SpaceMemberRole role, OffsetDateTime now) {
        return new SpaceDetailResponse(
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
                s.getUpdatedAt(),
                role
        );
    }
}
