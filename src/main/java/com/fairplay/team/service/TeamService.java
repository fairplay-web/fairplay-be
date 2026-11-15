package com.fairplay.team.service;

import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.TeamBuildingStatus;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.dto.response.TeamMemberResponse;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TeamService {
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final MembershipAccess membershipAccess;
    private final SpaceRepository spaceRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final UserRepository userRepository;
    private final EvaluationWorkGuard evaluationWorkGuard;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<Team> getTeams(UUID userId, Long spaceId) {
        getSpace(spaceId);
        membershipAccess.requireSpaceMember(spaceId, userId);
        return teamRepository.findBySpaceIdOrderByCreatedAtDescIdDesc(spaceId);
    }

    public TeamDetailResponse createTeam(UUID userId, Long spaceId, String name) {
        Space space = lockSpace(spaceId);
        membershipAccess.requireSpaceMember(spaceId, userId);
        LocalDateTime now = LocalDateTime.now(clock);
        space.requireTeamBuildingOpen(now);
        requireNoApprovedTeam(spaceId, userId);
        requireNoPendingApplication(spaceId, userId);
        Team savedTeam = teamRepository.save(new Team(spaceId, name, userId, now));
        teamMembershipRepository.save(new TeamMembership(
                savedTeam.getId(), spaceId, userId, TeamMembershipStatus.APPROVED, now));
        return buildTeamDetailResponse(savedTeam, userId);
    }

    @Transactional(readOnly = true)
    public TeamDetailResponse getTeamDetail(UUID userId, Long teamId) {
        Team team = getTeam(teamId);
        membershipAccess.requireSpaceMember(team.getSpaceId(), userId);
        return buildTeamDetailResponse(team, userId);
    }

    private TeamDetailResponse buildTeamDetailResponse(Team team, UUID userId) {
        Long teamId = team.getId();
        Space space = getSpace(team.getSpaceId());
        TeamMembershipStatus membershipStatus = teamMembershipRepository.findByTeamIdAndUserId(teamId, userId)
                .map(TeamMembership::getStatus).orElse(null);
        TeamBuildingStatus teamBuildingStatus = space.teamBuildingStatus(LocalDateTime.now(clock));
        boolean canApply = !space.isMembershipLocked()
                && (membershipStatus == null || membershipStatus == TeamMembershipStatus.REJECTED)
                && !hasApprovedTeam(space.getId(), userId)
                && !hasPendingApplication(space.getId(), userId);
        long approvedMemberCount = teamMembershipRepository.countByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED);
        return new TeamDetailResponse(team.getId(), team.getSpaceId(), team.getName(), team.getLeaderId(),
                team.getCreatedAt(), membershipStatus,
                approvedMemberCount, teamBuildingStatus, canApply,
                membershipStatus == TeamMembershipStatus.APPROVED && approvedMemberCount >= 2
                        && !evaluationWorkGuard.isWorkClosed(teamId));
    }

    @Transactional(readOnly = true)
    public List<TeamMemberResponse> getMembers(UUID userId, Long teamId) {
        Team team = getTeam(teamId);
        if (!spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), userId, SpaceMemberRole.MANAGER)) {
            membershipAccess.requireApprovedTeamMember(teamId, userId);
        }
        List<TeamMembership> memberships = teamMembershipRepository
                .findByTeamIdAndStatusOrderByRequestedAtDescIdDesc(teamId, TeamMembershipStatus.APPROVED);
        Map<UUID, String> names = memberNamesByUserId(memberships);
        return memberships.stream()
                .map(membership -> TeamMemberResponse.from(team, membership, names.get(membership.getUserId())))
                .toList();
    }

    private Map<UUID, String> memberNamesByUserId(List<TeamMembership> memberships) {
        return userRepository.findAllById(memberships.stream().map(TeamMembership::getUserId).toList()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
    }

    private boolean hasApprovedTeam(Long spaceId, UUID userId) {
        return teamMembershipRepository.existsBySpaceIdAndUserIdAndStatus(spaceId, userId, TeamMembershipStatus.APPROVED);
    }

    private void requireNoApprovedTeam(Long spaceId, UUID userId) {
        if (hasApprovedTeam(spaceId, userId)) throw TeamException.alreadyTeamMember();
    }

    private boolean hasPendingApplication(Long spaceId, UUID userId) {
        return teamMembershipRepository.existsBySpaceIdAndUserIdAndStatus(spaceId, userId, TeamMembershipStatus.PENDING);
    }

    private void requireNoPendingApplication(Long spaceId, UUID userId) {
        if (hasPendingApplication(spaceId, userId)) throw TeamException.applicationConflict();
    }

    private Space lockSpace(Long spaceId) {
        return spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private Space getSpace(Long spaceId) {
        return spaceRepository.findById(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private Team getTeam(Long teamId) {
        return teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
    }
}
