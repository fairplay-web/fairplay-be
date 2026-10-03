package com.fairplay.space.dto.response;

import com.fairplay.space.entity.SpaceJoinCode;
import java.time.OffsetDateTime;

public record JoinCodeLookupResponse(
        String code,
        OffsetDateTime expiresAt
) {
    public static JoinCodeLookupResponse from(SpaceJoinCode joinCode) {
        return new JoinCodeLookupResponse(joinCode.getCode(), joinCode.getExpiresAt());
    }
}
