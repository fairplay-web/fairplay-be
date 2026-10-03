package com.fairplay.team.dto.response;

import com.fairplay.space.entity.TeamBuildingStatus;
import com.fairplay.team.entity.TeamMembershipStatus;
import java.time.OffsetDateTime;
import java.util.UUID;

public record TeamDetailResponse(
        Long id, Long spaceId, String name, UUID leaderId, UUID deputyId, OffsetDateTime createdAt,
        TeamMembershipStatus myMembershipStatus, long approvedMemberCount,
        TeamBuildingStatus teamBuildingStatus, boolean canApply, boolean canCreateTask
) {
}
