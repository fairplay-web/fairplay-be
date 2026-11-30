package com.fairplay.dashboard.dto;

import com.fairplay.dashboard.repository.ManagerDashboardMemberRepository.Participant;
import com.fairplay.team.dto.response.TeamMemberResponse.Role;

public record ManagerDashboardMemberTeamResponse(Long teamId, String teamName, Role role) {
    public static ManagerDashboardMemberTeamResponse from(Participant participant, Role role) {
        return new ManagerDashboardMemberTeamResponse(participant.getTeamId(), participant.getTeamName(), role);
    }
}
