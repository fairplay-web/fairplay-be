package com.fairplay.space.dto.response;

import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import java.time.OffsetDateTime;

public record SpaceMembershipResponse(
        Long spaceId,
        SpaceMemberRole role,
        OffsetDateTime joinedAt
) {
    public static SpaceMembershipResponse from(SpaceMembership membership) {
        return new SpaceMembershipResponse(
                membership.getSpaceId(),
                membership.getRole(),
                membership.getJoinedAt()
        );
    }
}
