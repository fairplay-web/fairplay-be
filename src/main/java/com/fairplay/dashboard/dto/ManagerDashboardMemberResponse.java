package com.fairplay.dashboard.dto;

import com.fairplay.space.entity.SpaceMemberRole;
import java.time.LocalDateTime;
import java.util.UUID;

public record ManagerDashboardMemberResponse(
        UUID userId,
        String name,
        SpaceMemberRole role,
        LocalDateTime joinedAt,
        ManagerDashboardMemberTeamResponse team,
        boolean canRemove
) { }
