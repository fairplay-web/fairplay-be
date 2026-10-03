package com.fairplay.space.dto.response;

import com.fairplay.space.entity.SpaceJoinCode;
import java.time.OffsetDateTime;

public record SpaceJoinCodeResponse(
        Long spaceId,
        String code,
        OffsetDateTime createdAt,
        OffsetDateTime expiresAt
) {
    public static SpaceJoinCodeResponse from(SpaceJoinCode joinCode) {
        return new SpaceJoinCodeResponse(
                joinCode.getSpaceId(),
                joinCode.getCode(),
                joinCode.getCreatedAt(),
                joinCode.getExpiresAt()
        );
    }
}
