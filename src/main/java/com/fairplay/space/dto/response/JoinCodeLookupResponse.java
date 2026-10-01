package com.fairplay.space.dto.response;

import com.fairplay.space.entity.SpaceJoinCode;
import java.time.LocalDateTime;

public record JoinCodeLookupResponse(
        String code,
        LocalDateTime expiresAt
) {
    public static JoinCodeLookupResponse from(SpaceJoinCode joinCode) {
        return new JoinCodeLookupResponse(joinCode.getCode(), joinCode.getExpiresAt());
    }
}
