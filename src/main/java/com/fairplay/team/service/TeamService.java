package com.fairplay.team.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.notification.NotificationEvents;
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
import com.fairplay.team.dto.response.TeamApplicationResponse;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private final TeamLifecycleGuard lifecycleGuard;
    private final MembershipAccess membershipAccess;
    private final SpaceRepository spaceRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final UserRepository userRepository;
    private final ActivityLogService activityLogs;
    private final EvaluationWorkGuard evaluationWorkGuard;
    private final Clock clock;
    private final NotificationEvents notifications;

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

    public TeamMembership apply(UUID userId, Long teamId) {
        Space space = lockTeamSpace(teamId);
        membershipAccess.requireSpaceMember(space.getId(), userId);
        LocalDateTime now = LocalDateTime.now(clock);
        space.requireTeamBuildingOpen(now);
        TeamMembership existing = teamMembershipRepository.findByTeamIdAndUserId(teamId, userId).orElse(null);
        if (existing != null && existing.getStatus() != TeamMembershipStatus.REJECTED) {
            throw TeamException.applicationConflict();
        }
        requireNoApprovedTeam(space.getId(), userId);
        requireNoPendingApplication(space.getId(), userId);
        if (existing != null) {
            existing.reapply(now);
            return existing;
        }
        return teamMembershipRepository.save(new TeamMembership(
                teamId, space.getId(), userId, TeamMembershipStatus.PENDING, now));
    }

    public void cancelApplication(UUID userId, Long teamId) {
        Space space = lockTeamSpace(teamId);
        getTeam(teamId);
        membershipAccess.requireSpaceMember(space.getId(), userId);
        TeamMembership application = teamMembershipRepository.findByTeamIdAndUserId(teamId, userId)
                .orElseThrow(TeamException::applicationNotFound);
        if (application.getStatus() != TeamMembershipStatus.PENDING) throw TeamException.alreadyDecided();
        teamMembershipRepository.delete(application);
    }

    public TeamMembership decideApplication(UUID leaderId, Long applicationId, TeamMembershipStatus status) {
        Long spaceId = teamMembershipRepository.findSpaceIdById(applicationId)
                .orElseThrow(TeamException::applicationNotFound);
        Space space = lockSpace(spaceId);
        TeamMembership application = teamMembershipRepository.findById(applicationId)
                .orElseThrow(TeamException::applicationNotFound);
        if (status == TeamMembershipStatus.APPROVED) lifecycleGuard.lifecycle(application.getTeamId());
        Team team = status == TeamMembershipStatus.APPROVED
                ? teamRepository.findByIdForUpdate(application.getTeamId()).orElseThrow(TeamException::teamNotFound)
                : getTeam(application.getTeamId());
        membershipAccess.requireTeamLeader(team, leaderId);
        if (status == TeamMembershipStatus.PENDING) throw TeamException.invalidDecision();
        if (application.getStatus() != TeamMembershipStatus.PENDING) throw TeamException.alreadyDecided();
        LocalDateTime now = LocalDateTime.now(clock);
        if (status == TeamMembershipStatus.APPROVED) {
            space.requireTeamBuildingOpen(now);
            requireNoApprovedTeam(spaceId, application.getUserId());
        }
        application.decide(status, now);
        if (status == TeamMembershipStatus.APPROVED) team.incrementMembershipVersion();
        teamMembershipRepository.flush();
        activityLogs.record(leaderId, "TEAM_APPLICATION_DECIDED", "TEAM_APPLICATION", applicationId,
                Map.of("teamId", team.getId(), "userId", application.getUserId(), "status", "PENDING"),
                Map.of("teamId", team.getId(), "userId", application.getUserId(), "status", status.name()), now);
        notifications.applicationDecided(leaderId, application.getUserId(), team.getId(), applicationId,
                status == TeamMembershipStatus.APPROVED);
        return application;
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
        boolean canApply = teamBuildingStatus == TeamBuildingStatus.OPEN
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

    @Transactional(readOnly = true)
    public List<TeamApplicationResponse> getApplications(UUID userId, Long teamId, TeamMembershipStatus status) {
        Team team = getTeam(teamId);
        membershipAccess.requireTeamLeader(team, userId);
        boolean teamBuildingOpen = getSpace(team.getSpaceId()).teamBuildingStatus(LocalDateTime.now(clock)) == TeamBuildingStatus.OPEN;
        List<TeamMembership> memberships = teamMembershipRepository
                .findByTeamIdAndStatusOrderByRequestedAtDescIdDesc(teamId, status);
        Map<UUID, String> names = memberNamesByUserId(memberships);
        Set<UUID> approvedUserIds = new HashSet<>(teamMembershipRepository
                .findUserIdsBySpaceIdAndStatus(team.getSpaceId(), TeamMembershipStatus.APPROVED));
        return memberships.stream()
                .map(membership -> TeamApplicationResponse.from(membership, names.get(membership.getUserId()),
                        membership.getStatus() == TeamMembershipStatus.PENDING && teamBuildingOpen
                                && !approvedUserIds.contains(membership.getUserId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public TeamApplicationResponse applicationResponse(UUID callerId, TeamMembership membership) {
        Team team = getTeam(membership.getTeamId());
        boolean canApprove = team.getLeaderId().equals(callerId)
                && membership.getStatus() == TeamMembershipStatus.PENDING
                && getSpace(team.getSpaceId()).teamBuildingStatus(LocalDateTime.now(clock)) == TeamBuildingStatus.OPEN
                && !teamMembershipRepository.existsBySpaceIdAndUserIdAndStatus(team.getSpaceId(),
                    membership.getUserId(), TeamMembershipStatus.APPROVED);
        String name = userRepository.findById(membership.getUserId()).orElseThrow().getName();
        return TeamApplicationResponse.from(membership, name, canApprove);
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

    private Space lockTeamSpace(Long teamId) {
        return lockSpace(teamRepository.findSpaceIdById(teamId).orElseThrow(TeamException::teamNotFound));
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
