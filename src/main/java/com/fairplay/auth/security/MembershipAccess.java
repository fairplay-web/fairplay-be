package com.fairplay.auth.security;

import com.fairplay.common.api.ApiException;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MembershipAccess {
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final TeamMembershipRepository teamMembershipRepository;

    public void requireSpaceMember(Long spaceId, UUID userId) {
        if (!spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, userId)) {
            throw ApiException.forbidden();
        }
    }

    public void requireSpaceManager(Long spaceId, UUID userId) {
        if (!spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(spaceId, userId, SpaceMemberRole.MANAGER)) {
            throw ApiException.forbidden();
        }
    }

    public void requireApprovedTeamMember(Long teamId, UUID userId) {
        if (!teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(teamId, userId, TeamMembershipStatus.APPROVED)) {
            throw ApiException.forbidden();
        }
    }

    public void requireTeamReadAccess(Team team, UUID userId) {
        if (spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(
                team.getSpaceId(), userId, SpaceMemberRole.MANAGER)) return;
        requireApprovedTeamMember(team.getId(), userId);
    }

    public void requireTeamLeader(Team team, UUID userId) {
        requireApprovedTeamMember(team.getId(), userId);
        if (!team.getLeaderId().equals(userId)) {
            throw ApiException.forbidden();
        }
    }
}
