package com.fairplay.team.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.space.entity.Space;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamMembershipWorkRepository;
import com.fairplay.team.repository.TeamRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TeamLeaveService {
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamMembershipWorkRepository workRepository;
    private final TeamLifecycleGuard lifecycleGuard;
    private final MembershipAccess membershipAccess;
    private final SpaceRepository spaceRepository;
    private final ActivityLogService activityLogs;
    private final Clock clock;

    public void leaveTeam(UUID userId, Long teamId, UUID nextLeaderId) {
        Space space = lockTeamSpace(teamId);
        lifecycleGuard.lifecycle(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        requireMembershipUnlocked(space);
        List<TeamMembership> approvedMembers = approvedMemberships(teamId);
        if (approvedMembers.size() == 1) throw TeamException.lastMemberMustDeleteTeam();
        requireValidNextLeader(team, userId, nextLeaderId, approvedMembers);
        boolean leaderLeaving = team.getLeaderId().equals(userId);
        requireNoLeaveDependencies(teamId, userId);
        if (leaderLeaving) team.transferLeadership(nextLeaderId);
        teamMembershipRepository.deleteByTeamIdAndUserId(teamId, userId);
        team.incrementMembershipVersion();
        teamMembershipRepository.flush();
        activityLogs.record(userId, "TEAM_LEFT", "TEAM", teamId, Map.of("teamId", teamId),
                Map.of("teamId", teamId, "leaderId", team.getLeaderId()), LocalDateTime.now(clock));
    }

    private void requireValidNextLeader(Team team, UUID userId, UUID nextLeaderId,
                                       List<TeamMembership> approvedMembers) {
        boolean leaderLeaving = team.getLeaderId().equals(userId);
        if (leaderLeaving) {
            if (nextLeaderId == null || nextLeaderId.equals(userId)
                    || approvedMembers.stream().noneMatch(member -> member.getUserId().equals(nextLeaderId))) {
                throw TeamException.invalidNextLeader();
            }
        } else if (nextLeaderId != null) {
            throw ApiException.invalidRequest();
        }
    }

    private void requireNoLeaveDependencies(Long teamId, UUID userId) {
        if (workRepository.hasWorkDependencies(teamId, userId)) throw TeamException.leaveHasDependencies();
    }

    private List<TeamMembership> approvedMemberships(Long teamId) {
        return teamMembershipRepository.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED);
    }

    private void requireMembershipUnlocked(Space space) {
        if (space.getMembershipLockedAt() != null) throw SpaceException.membershipLocked();
    }

    private Space lockTeamSpace(Long teamId) {
        return lockSpace(teamRepository.findSpaceIdById(teamId).orElseThrow(TeamException::teamNotFound));
    }

    private Space lockSpace(Long spaceId) {
        return spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }
}
