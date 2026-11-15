package com.fairplay.team.service;

import com.fairplay.notification.NotificationEvents;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.TeamBuildingStatus;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.dto.response.TeamDeletionConsentSummaryResponse;
import com.fairplay.team.dto.response.TeamDeletionRequestResponse;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamDeletionConsent;
import com.fairplay.team.entity.TeamDeletionConsentDecision;
import com.fairplay.team.entity.TeamDeletionRequest;
import com.fairplay.team.entity.TeamDeletionRequestStatus;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamDeletionConsentRepository;
import com.fairplay.team.repository.TeamDeletionRequestRepository;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TeamDeletionService {
    private final NotificationEvents notificationEvents;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamDeletionRequestRepository teamDeletionRequestRepository;
    private final TeamDeletionConsentRepository teamDeletionConsentRepository;
    private final TaskRepository taskRepository;
    private final DeliverableRepository deliverableRepository;
    private final FileCleanupService fileCleanupService;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final MembershipAccess membershipAccess;
    private final SpaceRepository spaceRepository;
    private final UserRepository userRepository;
    private final ActivityLogService activityLogService;
    private final Clock clock;

    public DeletionRequestCreation createDeletionRequest(UUID userId, Long teamId) {
        Space space = lockTeamSpace(teamId);
        teamLifecycleGuard.acquireExclusiveTeamLock(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
        membershipAccess.requireTeamLeader(team, userId);
        space.requireMembershipUnlocked();
        requireLastTeamDeletionAllowed(space);
        TeamDeletionRequest existing = teamDeletionRequestRepository.findByTeamId(teamId).orElse(null);
        if (existing != null && existing.isCurrentFor(team.getMembershipVersion())) {
            return new DeletionRequestCreation(deletionResponse(existing, team, userId), false);
        }
        if (existing != null) {
            teamDeletionRequestRepository.delete(existing);
            teamDeletionRequestRepository.flush();
        }
        List<TeamMembership> approved = approvedMemberships(teamId);
        int taskCount = taskRepository.findByTeamIdOrderByCreatedAtDescIdDesc(teamId).size();
        int deliverableCount = teamDeliverables(teamId).size();
        TeamDeletionRequest request = teamDeletionRequestRepository.saveAndFlush(new TeamDeletionRequest(teamId, userId,
                LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS), team.getMembershipVersion(), taskCount, deliverableCount));
        teamDeletionConsentRepository.saveAll(approved.stream()
                .map(member -> new TeamDeletionConsent(request.getId(), member.getUserId())).toList());
        return new DeletionRequestCreation(deletionResponse(request, team, userId), true);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TeamDeletionRequestResponse getDeletionRequest(UUID userId, Long teamId) {
        Team team = getTeam(teamId);
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        TeamDeletionRequest request = teamDeletionRequestRepository.findByTeamId(teamId).orElseThrow(TeamException::deletionRequestNotFound);
        return deletionResponse(request, team, userId);
    }

    public TeamDeletionRequestResponse updateDeletionConsent(UUID userId, Long requestId, boolean agree) {
        Long teamId = teamDeletionRequestRepository.findTeamIdById(requestId).orElseThrow(TeamException::deletionRequestNotFound);
        Space space = lockSpace(teamRepository.findSpaceIdById(teamId).orElseThrow(TeamException::deletionRequestNotFound));
        teamLifecycleGuard.acquireExclusiveTeamLock(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::deletionRequestNotFound);
        TeamDeletionRequest request = teamDeletionRequestRepository.findByIdForUpdate(requestId)
                .orElseThrow(TeamException::deletionRequestNotFound);
        membershipAccess.requireApprovedTeamMember(team.getId(), userId);
        if (agree) space.requireMembershipUnlocked();
        if (!request.isCancelled() && !request.isCurrentFor(team.getMembershipVersion())) {
            throw TeamException.deletionRequestInvalidated();
        }
        TeamDeletionConsent consent = teamDeletionConsentRepository.findByRequestIdAndUserId(requestId, userId)
                .orElseThrow(ApiException::forbidden);
        if (request.isCancelled()) {
            if (!agree && consent.getDecision() == TeamDeletionConsentDecision.REJECTED) {
                return deletionResponse(request, team, userId);
            }
            throw TeamException.deletionRequestCancelled();
        }
        if (consent.setAgreed(agree, LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS))) {
            request.incrementVersion();
            if (!agree) request.cancel();
            teamDeletionRequestRepository.flush();
        }
        return deletionResponse(request, team, userId);
    }

    public void deleteTeam(UUID userId, Long teamId, Long requestId, Long expectedVersion) {
        Space space = lockTeamSpace(teamId);
        teamLifecycleGuard.acquireExclusiveTeamLock(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
        membershipAccess.requireTeamLeader(team, userId);
        space.requireMembershipUnlocked();
        requireLastTeamDeletionAllowed(space);
        TeamDeletionRequest request = teamDeletionRequestRepository.findByTeamId(teamId)
                .orElseThrow(TeamException::deletionRequestNotFound);
        requireMatchingDeletionRequest(request, team, requestId, expectedVersion);
        requireAllMemberConsents(teamId, requestId);
        for (Deliverable deliverable : teamDeliverables(teamId)) {
            fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
        }
        notificationEvents.cancelTeam(teamId);
        teamRepository.delete(team);
        teamRepository.flush();
        activityLogService.record(userId, "TEAM_DELETED", "TEAM", teamId, Map.of(),
                Map.of("teamId", teamId, "deletionRequestId", requestId), LocalDateTime.now(clock));
    }

    private void requireMatchingDeletionRequest(TeamDeletionRequest request, Team team,
                                               Long requestId, Long expectedVersion) {
        if (!request.getId().equals(requestId)) throw TeamException.deletionRequestInvalidated();
        if (request.isCancelled()) throw TeamException.deletionRequestCancelled();
        if (!request.getVersion().equals(expectedVersion)) throw TeamException.deletionVersionConflict();
        if (!request.isCurrentFor(team.getMembershipVersion())) throw TeamException.deletionRequestInvalidated();
    }

    private void requireAllMemberConsents(Long teamId, Long requestId) {
        List<TeamMembership> approved = approvedMemberships(teamId);
        Map<UUID, TeamDeletionConsent> consentByUser = teamDeletionConsentRepository.findByRequestId(requestId).stream()
                .collect(Collectors.toMap(TeamDeletionConsent::getUserId, consent -> consent));
        if (approved.isEmpty() || approved.stream().anyMatch(member ->
                !consentByUser.containsKey(member.getUserId()) || !consentByUser.get(member.getUserId()).isAgreed())) {
            throw TeamException.deletionConsentIncomplete();
        }
    }

    private TeamDeletionRequestResponse deletionResponse(TeamDeletionRequest request, Team team, UUID callerId) {
        List<TeamDeletionConsent> consents = teamDeletionConsentRepository.findByRequestId(request.getId());
        Map<UUID, TeamDeletionConsent> consentByUser = consents.stream()
                .collect(Collectors.toMap(TeamDeletionConsent::getUserId, consent -> consent));
        Map<UUID, String> names = userRepository.findAllById(consentByUser.keySet()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
        List<TeamDeletionConsentSummaryResponse> members = consents.stream()
                .sorted(Comparator.comparing(consent -> consent.getUserId().toString()))
                .map(consent -> new TeamDeletionConsentSummaryResponse(consent.getUserId(), names.get(consent.getUserId()),
                        consent.getConsentedAt(), consent.getDecision())).toList();
        boolean isDeletionRequestCurrent = request.isCurrentFor(team.getMembershipVersion());
        TeamDeletionRequestStatus status = deletionStatus(request, isDeletionRequestCurrent, consents);
        boolean canDelete = status == TeamDeletionRequestStatus.READY && team.getLeaderId().equals(callerId)
                && canDeleteFromSpace(getSpace(team.getSpaceId()));
        return new TeamDeletionRequestResponse(request.getId(), request.getTeamId(), status, request.getVersion(),
                request.getRequestedBy(), request.getRequestedAt(), canDelete, request.getTaskCount(),
                request.getDeliverableCount(), members, isDeletionRequestCurrent);
    }

    private TeamDeletionRequestStatus deletionStatus(TeamDeletionRequest request, boolean isDeletionRequestCurrent,
                                                     List<TeamDeletionConsent> consents) {
        if (request.isCancelled()) return TeamDeletionRequestStatus.CANCELLED;
        if (!isDeletionRequestCurrent) return TeamDeletionRequestStatus.INVALIDATED;
        if (consents.stream().allMatch(TeamDeletionConsent::isAgreed)) return TeamDeletionRequestStatus.READY;
        return TeamDeletionRequestStatus.PENDING;
    }

    private List<Deliverable> teamDeliverables(Long teamId) {
        return deliverableRepository.findByTeamIdOrderByCreatedAtDescIdDesc(teamId, Pageable.unpaged()).stream()
                .sorted(Comparator.comparing(Deliverable::getId)).toList();
    }

    private List<TeamMembership> approvedMemberships(Long teamId) {
        return teamMembershipRepository.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED);
    }

    private void requireLastTeamDeletionAllowed(Space space) {
        if (!lastTeamDeletionAllowed(space)) throw TeamException.lastTeamDeletionNotAllowed();
    }

    private boolean canDeleteFromSpace(Space space) {
        return !space.isMembershipLocked() && lastTeamDeletionAllowed(space);
    }

    private boolean lastTeamDeletionAllowed(Space space) {
        return space.teamBuildingStatus(LocalDateTime.now(clock)) == TeamBuildingStatus.OPEN
                || teamRepository.countBySpaceId(space.getId()) > 1;
    }

    public record DeletionRequestCreation(TeamDeletionRequestResponse response, boolean created) { }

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
