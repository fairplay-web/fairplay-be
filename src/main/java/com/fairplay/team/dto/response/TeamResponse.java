package com.fairplay.team.dto.response;

import com.fairplay.team.entity.Team;
import java.time.OffsetDateTime;
import java.util.UUID;

public record TeamResponse(
        Long id,
        Long spaceId,
        String name,
        UUID leaderId,
        UUID deputyId,
        OffsetDateTime createdAt
) {
    public static TeamResponse from(Team team) {
        return new TeamResponse(
                team.getId(),
                team.getSpaceId(),
                team.getName(),
                team.getLeaderId(),
                team.getDeputyId(),
                team.getCreatedAt()
        );
    }
}
