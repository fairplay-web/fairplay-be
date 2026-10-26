package com.fairplay.space.dto.response;

import com.fairplay.space.entity.Space;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.TeamBuildingStatus;
import java.time.LocalDateTime;

public record SpaceResponse(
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
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        SpaceMemberRole myRole,
        ReportWeights reportWeights
) {
    public static SpaceResponse from(Space space, SpaceMemberRole role, LocalDateTime now) {
        return new SpaceResponse(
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
                role,
                space.getReportWeights()
        );
    }
}
