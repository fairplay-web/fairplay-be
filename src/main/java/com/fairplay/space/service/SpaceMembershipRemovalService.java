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
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.repository.TeamTaskAssigneeRepository;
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
    private final TeamTaskAssigneeRepository teamTaskAssigneeRepository;
    private final TeamRepository teamRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final ActivityLogService activityLogService;
    private final Clock clock;

    @Transactional
    public void removeMember(UUID managerId, Long spaceId, UUID targetUserId) {
        Space space = spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
        membershipAccess.requireSpaceManager(spaceId, managerId);
        SpaceMembership spaceMembership = spaceMembershipRepository.findBySpaceIdAndUserId(spaceId, targetUserId)
                .orElseThrow(SpaceException::memberNotFound);
        if (spaceMembership.getRole() == SpaceMemberRole.MANAGER || managerId.equals(targetUserId)) {
            throw SpaceException.managerRemovalNotAllowed();
        }
        if (space.getMembershipLockedAt() != null) throw SpaceException.membershipLocked();

        List<TeamMembership> teamMemberships = teamMembershipRepository
                .findBySpaceIdAndUserIdOrderByTeamIdAsc(spaceId, targetUserId);
        Map<Long, Team> lockedTeamsById = lockTeams(teamMemberships);
        for (TeamMembership teamMembership : teamMemberships) {
            if (teamMembership.getStatus() == TeamMembershipStatus.APPROVED
                    && lockedTeamsById.get(teamMembership.getTeamId()).getLeaderId().equals(targetUserId)) {
                throw SpaceException.teamLeaderRemovalNotAllowed();
            }
        }
        List<Long> teamIds = List.copyOf(lockedTeamsById.keySet());
        if (!teamIds.isEmpty() && teamTaskAssigneeRepository.findAssigneesByTeamIds(teamIds).stream()
                .anyMatch(assignee -> assignee.getUserId().equals(targetUserId))) {
            throw SpaceException.memberHasDependencies();
        }

        List<Map<String, Object>> affectedTeams = teamMemberships.stream()
                .map(teamMembership -> Map.<String, Object>of("teamId", teamMembership.getTeamId(),
                        "status", teamMembership.getStatus())).toList();
        for (TeamMembership teamMembership : teamMemberships) {
            if (teamMembership.getStatus() == TeamMembershipStatus.APPROVED) {
                lockedTeamsById.get(teamMembership.getTeamId()).incrementMembershipVersion();
            }
        }
        teamMembershipRepository.deleteAll(teamMemberships);
        spaceMembershipRepository.delete(spaceMembership);
        spaceMembershipRepository.flush();
        activityLogService.record(managerId, "SPACE_MEMBER_REMOVED", "SPACE_MEMBERSHIP", spaceMembership.getId(),
                Map.of("spaceId", spaceId, "removedUserId", targetUserId, "role", spaceMembership.getRole(),
                        "affectedTeams", affectedTeams),
                Map.of("spaceId", spaceId, "removedUserId", targetUserId, "removedTeamIds", teamIds),
                LocalDateTime.now(clock));
    }

    private Map<Long, Team> lockTeams(List<TeamMembership> memberships) {
        Map<Long, Team> lockedTeamsById = new LinkedHashMap<>();
        for (TeamMembership membership : memberships) {
            teamLifecycleGuard.acquireExclusiveTeamLock(membership.getTeamId());
            lockedTeamsById.put(membership.getTeamId(), teamRepository.findByIdForUpdate(membership.getTeamId())
                    .orElseThrow(TeamException::teamNotFound));
        }
        return lockedTeamsById;
    }
}
