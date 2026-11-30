package com.fairplay.dashboard.dto;

import com.fairplay.dashboard.repository.ManagerDashboardMemberRepository.Participant;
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
) {
    public static ManagerDashboardMemberResponse from(Participant participant,
            ManagerDashboardMemberTeamResponse team, boolean canRemove) {
        return new ManagerDashboardMemberResponse(participant.getUserId(), participant.getName(), participant.getRole(),
                participant.getJoinedAt(), team, canRemove);
    }
}
