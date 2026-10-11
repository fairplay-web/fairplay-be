package com.fairplay.team.dto.response;

import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import java.util.UUID;

public record TeamMemberResponse(UUID userId, String name, Role role) {
    public enum Role { LEADER, DEPUTY, MEMBER }

    public static TeamMemberResponse from(Team team, TeamMembership membership, String name) {
        UUID userId = membership.getUserId();
        return new TeamMemberResponse(userId, name, roleOf(team, userId));
    }

    private static Role roleOf(Team team, UUID userId) {
        if (team.getLeaderId().equals(userId)) return Role.LEADER;
        if (userId.equals(team.getDeputyId())) return Role.DEPUTY;
        return Role.MEMBER;
    }
}
