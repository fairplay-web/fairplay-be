package com.fairplay.dashboard.dto;

import com.fairplay.team.dto.response.TeamMemberResponse.Role;

public record ManagerDashboardMemberTeamResponse(Long teamId, String teamName, Role role) { }
