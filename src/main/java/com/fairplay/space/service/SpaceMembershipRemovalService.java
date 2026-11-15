package com.fairplay.space.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamMembershipWorkRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SpaceMembershipRemovalService {
    private final SpaceRepository spaceRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final MembershipAccess membershipAccess;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamMembershipWorkRepository workRepository;
    private final TeamRepository teamRepository;
    private final TeamLifecycleGuard lifecycleGuard;
    private final ActivityLogService activityLogs;
    private final Clock clock;

    @Transactional
    public void removeMember(UUID managerId, Long spaceId, UUID userId) {
        Space space = spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
        membershipAccess.requireSpaceManager(spaceId, managerId);
        SpaceMembership membership = spaceMembershipRepository.findBySpaceIdAndUserId(spaceId, userId)
                .orElseThrow(SpaceException::memberNotFound);
        if (membership.getRole() == SpaceMemberRole.MANAGER || managerId.equals(userId)) {
            throw SpaceException.managerRemovalNotAllowed();
        }
        if (space.getMembershipLockedAt() != null) throw SpaceException.membershipLocked();

        List<TeamMembership> teamMemberships = teamMembershipRepository
                .findBySpaceIdAndUserIdOrderByTeamIdAsc(spaceId, userId);
        Map<Long, Team> teams = lockTeams(teamMemberships);
        for (TeamMembership teamMembership : teamMemberships) {
            if (teamMembership.getStatus() == TeamMembershipStatus.APPROVED
                    && teams.get(teamMembership.getTeamId()).getLeaderId().equals(userId)) {
                throw SpaceException.teamLeaderRemovalNotAllowed();
            }
        }
        List<Long> teamIds = List.copyOf(teams.keySet());
        if (!teamIds.isEmpty() && workRepository.findTaskDependencies(teamIds).stream()
                .anyMatch(dependency -> dependency.getUserId().equals(userId))) {
            throw SpaceException.memberHasDependencies();
        }

        List<Map<String, Object>> affectedTeams = teamMemberships.stream()
                .map(teamMembership -> Map.<String, Object>of("teamId", teamMembership.getTeamId(),
                        "status", teamMembership.getStatus())).toList();
        for (TeamMembership teamMembership : teamMemberships) {
            if (teamMembership.getStatus() == TeamMembershipStatus.APPROVED) {
                teams.get(teamMembership.getTeamId()).incrementMembershipVersion();
            }
        }
        teamMembershipRepository.deleteAll(teamMemberships);
        spaceMembershipRepository.delete(membership);
        spaceMembershipRepository.flush();
        activityLogs.record(managerId, "SPACE_MEMBER_REMOVED", "SPACE_MEMBERSHIP", membership.getId(),
                Map.of("spaceId", spaceId, "removedUserId", userId, "role", membership.getRole(),
                        "affectedTeams", affectedTeams),
                Map.of("spaceId", spaceId, "removedUserId", userId, "removedTeamIds", teamIds),
                LocalDateTime.now(clock));
    }

    private Map<Long, Team> lockTeams(List<TeamMembership> memberships) {
        Map<Long, Team> teams = new LinkedHashMap<>();
        for (TeamMembership membership : memberships) {
            lifecycleGuard.lifecycle(membership.getTeamId());
            teams.put(membership.getTeamId(), teamRepository.findByIdForUpdate(membership.getTeamId())
                    .orElseThrow(TeamException::teamNotFound));
        }
        return teams;
    }
}
