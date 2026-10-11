package com.fairplay.team.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.space.entity.Space;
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
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamDeletionRequestRepository deletionRequests;
    private final TeamDeletionConsentRepository deletionConsents;
    private final TaskRepository tasks;
    private final DeliverableRepository deliverables;
    private final FileCleanupService fileCleanupService;
    private final TeamLifecycleGuard lifecycleGuard;
    private final MembershipAccess access;
    private final SpaceRepository spaces;
    private final UserRepository users;
    private final ActivityLogService activityLogs;
    private final Clock clock;

    public DeletionRequestCreation createDeletionRequest(UUID userId, Long teamId) {
        Space space = lockTeamSpace(teamId);
        lifecycleGuard.lifecycle(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
        access.requireTeamLeader(team, userId);
        requireMembershipUnlocked(space);
        TeamDeletionRequest existing = deletionRequests.findByTeamId(teamId).orElse(null);
        if (existing != null && isCurrent(existing, team)) {
            return new DeletionRequestCreation(deletionResponse(existing, team, userId), false);
        }
        if (existing != null) {
            deletionRequests.delete(existing);
            deletionRequests.flush();
        }
        List<TeamMembership> approved = approvedMemberships(teamId);
        int taskCount = tasks.findByTeamIdOrderByCreatedAtDescIdDesc(teamId).size();
        int deliverableCount = teamDeliverables(teamId).size();
        TeamDeletionRequest request = deletionRequests.saveAndFlush(new TeamDeletionRequest(teamId, userId,
                OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS), team.getMembershipVersion(), taskCount, deliverableCount));
        deletionConsents.saveAll(approved.stream()
                .map(member -> new TeamDeletionConsent(request.getId(), member.getUserId())).toList());
        return new DeletionRequestCreation(deletionResponse(request, team, userId), true);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TeamDeletionRequestResponse getDeletionRequest(UUID userId, Long teamId) {
        Team team = getTeam(teamId);
        access.requireApprovedTeamMember(teamId, userId);
        TeamDeletionRequest request = deletionRequests.findByTeamId(teamId).orElseThrow(TeamException::deletionRequestNotFound);
        return deletionResponse(request, team, userId);
    }

    public TeamDeletionRequestResponse updateDeletionConsent(UUID userId, Long requestId, boolean agree) {
        Long teamId = deletionRequests.findTeamIdById(requestId).orElseThrow(TeamException::deletionRequestNotFound);
        Space space = lockSpace(teamRepository.findSpaceIdById(teamId).orElseThrow(TeamException::deletionRequestNotFound));
        lifecycleGuard.lifecycle(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::deletionRequestNotFound);
        TeamDeletionRequest request = deletionRequests.findByIdForUpdate(requestId)
                .orElseThrow(TeamException::deletionRequestNotFound);
        access.requireApprovedTeamMember(team.getId(), userId);
        if (agree) requireMembershipUnlocked(space);
        if (!request.isCancelled() && !isCurrent(request, team)) throw TeamException.deletionRequestInvalidated();
        TeamDeletionConsent consent = deletionConsents.findByRequestIdAndUserId(requestId, userId)
                .orElseThrow(ApiException::forbidden);
        if (request.isCancelled()) {
            if (!agree && consent.getDecision() == TeamDeletionConsentDecision.REJECTED) {
                return deletionResponse(request, team, userId);
            }
            throw TeamException.deletionRequestCancelled();
        }
        if (consent.setAgreed(agree, OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS))) {
            request.incrementVersion();
            if (!agree) request.cancel();
            deletionRequests.flush();
        }
        return deletionResponse(request, team, userId);
    }

    public void deleteTeam(UUID userId, Long teamId, Long requestId, Long expectedVersion) {
        Space space = lockTeamSpace(teamId);
        lifecycleGuard.lifecycle(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
        access.requireTeamLeader(team, userId);
        requireMembershipUnlocked(space);
        TeamDeletionRequest request = deletionRequests.findByTeamId(teamId)
                .orElseThrow(TeamException::deletionRequestNotFound);
        if (!request.getId().equals(requestId)) throw TeamException.deletionRequestInvalidated();
        if (request.isCancelled()) throw TeamException.deletionRequestCancelled();
        if (!request.getVersion().equals(expectedVersion)) throw TeamException.deletionVersionConflict();
        if (!isCurrent(request, team)) throw TeamException.deletionRequestInvalidated();
        List<TeamMembership> approved = approvedMemberships(teamId);
        Map<UUID, TeamDeletionConsent> consentByUser = deletionConsents.findByRequestId(requestId).stream()
                .collect(Collectors.toMap(TeamDeletionConsent::getUserId, consent -> consent));
        if (approved.isEmpty() || approved.stream().anyMatch(member ->
                !consentByUser.containsKey(member.getUserId()) || !consentByUser.get(member.getUserId()).isAgreed())) {
            throw TeamException.deletionConsentIncomplete();
        }
        for (Deliverable deliverable : teamDeliverables(teamId)) {
            fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
        }
        teamRepository.delete(team);
        teamRepository.flush();
        activityLogs.record(userId, "TEAM_DELETED", "TEAM", teamId, Map.of(),
                Map.of("teamId", teamId, "deletionRequestId", requestId), OffsetDateTime.now(clock));
    }

    private TeamDeletionRequestResponse deletionResponse(TeamDeletionRequest request, Team team, UUID callerId) {
        List<TeamDeletionConsent> consents = deletionConsents.findByRequestId(request.getId());
        Map<UUID, TeamDeletionConsent> consentByUser = consents.stream()
                .collect(Collectors.toMap(TeamDeletionConsent::getUserId, consent -> consent));
        Map<UUID, String> names = users.findAllById(consentByUser.keySet()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
        List<TeamDeletionConsentSummaryResponse> members = new ArrayList<>(consents.stream()
                .sorted(Comparator.comparing(consent -> consent.getUserId().toString()))
                .map(consent -> new TeamDeletionConsentSummaryResponse(consent.getUserId(), names.get(consent.getUserId()),
                        consent.getConsentedAt(), consent.getDecision())).toList());
        boolean current = isCurrent(request, team);
        int agreedCount = (int) consents.stream().filter(TeamDeletionConsent::isAgreed).count();
        TeamDeletionRequestStatus status = request.isCancelled() ? TeamDeletionRequestStatus.CANCELLED
                : !current ? TeamDeletionRequestStatus.INVALIDATED
                : agreedCount == consents.size() ? TeamDeletionRequestStatus.READY : TeamDeletionRequestStatus.PENDING;
        boolean canDelete = status == TeamDeletionRequestStatus.READY && team.getLeaderId().equals(callerId)
                && getSpace(team.getSpaceId()).getMembershipLockedAt() == null;
        return new TeamDeletionRequestResponse(request.getId(), request.getTeamId(), status, request.getVersion(),
                request.getRequestedBy(), request.getRequestedAt(), canDelete, request.getTaskCount(),
                request.getDeliverableCount(), members, current);
    }

    private boolean isCurrent(TeamDeletionRequest request, Team team) {
        return !request.isCancelled()
                && request.getTargetMembershipVersion().equals(team.getMembershipVersion());
    }

    private List<Deliverable> teamDeliverables(Long teamId) {
        return deliverables.findByTeamIdOrderByCreatedAtDescIdDesc(teamId, Pageable.unpaged()).stream()
                .sorted(Comparator.comparing(Deliverable::getId)).toList();
    }

    private List<TeamMembership> approvedMemberships(Long teamId) {
        return teamMembershipRepository.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED);
    }

    private void requireMembershipUnlocked(Space space) {
        if (space.getMembershipLockedAt() != null) throw SpaceException.membershipLocked();
    }

    public record DeletionRequestCreation(TeamDeletionRequestResponse response, boolean created) { }

    private Space lockTeamSpace(Long teamId) {
        return lockSpace(teamRepository.findSpaceIdById(teamId).orElseThrow(TeamException::teamNotFound));
    }

    private Space lockSpace(Long spaceId) {
        return spaces.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private Space getSpace(Long spaceId) {
        return spaces.findById(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private Team getTeam(Long teamId) {
        return teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
    }
}
