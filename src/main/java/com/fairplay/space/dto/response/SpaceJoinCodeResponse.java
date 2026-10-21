package com.fairplay.space.dto.response;

import com.fairplay.space.entity.SpaceJoinCode;
import java.time.LocalDateTime;

public record SpaceJoinCodeResponse(
        Long spaceId,
        String code,
        LocalDateTime createdAt,
        LocalDateTime expiresAt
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
