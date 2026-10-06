package com.fairplay.team.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.repository.TaskApprovalRepository;
import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.TeamBuildingStatus;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.dto.response.TeamApplicationSummaryResponse;
import com.fairplay.team.dto.response.TeamDeletionConsentSummaryResponse;
import com.fairplay.team.dto.response.TeamDeletionRequestResponse;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.dto.response.TeamMemberResponse;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamDeletionConsent;
import com.fairplay.team.entity.TeamDeletionConsentDecision;
import com.fairplay.team.entity.TeamDeletionRequest;
import com.fairplay.team.entity.TeamDeletionRequestStatus;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamDeletionConsentRepository;
import com.fairplay.team.repository.TeamDeletionRequestRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

@Service
@RequiredArgsConstructor
@Transactional
public class TeamService {
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamDeletionRequestRepository deletionRequests;
    private final TeamDeletionConsentRepository deletionConsents;
    private final TaskRepository tasks;
    private final TaskAssignmentRepository assignments;
    private final TaskApprovalRepository approvals;
    private final DeliverableRepository deliverables;
    private final FileCleanupService fileCleanupService;
    private final TeamLifecycleGuard lifecycleGuard;
    private final MembershipAccess access;
    private final SpaceRepository spaces;
    private final SpaceMembershipRepository spaceMemberships;
    private final UserRepository users;
    private final ActivityLogService activityLogs;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<Team> getTeams(UUID userId, Long spaceId) {
        getSpace(spaceId);
        access.requireSpaceMember(spaceId, userId);
        return teamRepository.findBySpaceIdOrderByCreatedAtDescIdDesc(spaceId);
    }

    public Team createTeam(UUID userId, Long spaceId, String name) {
        Space space = lockSpace(spaceId);
        access.requireSpaceMember(spaceId, userId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        space.requireTeamBuildingOpen(now);
        requireNoApprovedTeam(spaceId, userId);
        Team savedTeam = teamRepository.save(new Team(spaceId, name, userId, now));
        teamMembershipRepository.save(new TeamMembership(
                savedTeam.getId(), spaceId, userId, TeamMembershipStatus.APPROVED, now));
        return savedTeam;
    }

    public TeamMembership apply(UUID userId, Long teamId) {
        Space space = lockTeamSpace(teamId);
        access.requireSpaceMember(space.getId(), userId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        space.requireTeamBuildingOpen(now);
        TeamMembership existing = teamMembershipRepository.findByTeamIdAndUserId(teamId, userId).orElse(null);
        if (existing != null && existing.getStatus() != TeamMembershipStatus.REJECTED) {
            throw TeamException.applicationConflict();
        }
        requireNoApprovedTeam(space.getId(), userId);
        if (existing != null) {
            existing.reapply(now);
            return existing;
        }
        return teamMembershipRepository.save(new TeamMembership(
                teamId, space.getId(), userId, TeamMembershipStatus.PENDING, now));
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
        access.requireTeamLeader(team, leaderId);
        if (status == TeamMembershipStatus.PENDING) throw TeamException.invalidDecision();
        if (application.getStatus() != TeamMembershipStatus.PENDING) throw TeamException.alreadyDecided();
        OffsetDateTime now = OffsetDateTime.now(clock);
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
        return application;
    }

    public Team assignDeputy(UUID leaderId, Long teamId, UUID deputyId) {
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
        access.requireTeamLeader(team, leaderId);
        if (team.getLeaderId().equals(deputyId)
                || !teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(teamId, deputyId, TeamMembershipStatus.APPROVED)) {
            throw TeamException.invalidDeputy();
        }
        Map<String, Object> before = new HashMap<>();
        before.put("deputyId", team.getDeputyId());
        team.assignDeputy(deputyId);
        teamRepository.flush();
        activityLogs.record(leaderId, "TEAM_DEPUTY_ASSIGNED", "TEAM", teamId,
                before, Map.of("deputyId", deputyId), OffsetDateTime.now(clock));
        return team;
    }

    @Transactional(readOnly = true)
    public TeamDetailResponse getTeamDetail(UUID userId, Long teamId) {
        Team team = getTeam(teamId);
        access.requireSpaceMember(team.getSpaceId(), userId);
        Space space = getSpace(team.getSpaceId());
        TeamMembershipStatus membership = teamMembershipRepository.findByTeamIdAndUserId(teamId, userId)
                .map(TeamMembership::getStatus).orElse(null);
        TeamBuildingStatus building = space.teamBuildingStatus(OffsetDateTime.now(clock));
        boolean canApply = building == TeamBuildingStatus.OPEN
                && (membership == null || membership == TeamMembershipStatus.REJECTED)
                && !hasApprovedTeam(space.getId(), userId);
        long approvedMemberCount = teamMembershipRepository.countByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED);
        return new TeamDetailResponse(team.getId(), team.getSpaceId(), team.getName(), team.getLeaderId(),
                team.getDeputyId(), team.getCreatedAt(), membership,
                approvedMemberCount, building, canApply,
                membership == TeamMembershipStatus.APPROVED && approvedMemberCount >= 2);
    }

    @Transactional(readOnly = true)
    public List<TeamMemberResponse> getMembers(UUID userId, Long teamId) {
        Team team = getTeam(teamId);
        if (!spaceMemberships.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), userId, SpaceMemberRole.MANAGER)) {
            access.requireApprovedTeamMember(teamId, userId);
        }
        List<TeamMembership> memberships = teamMembershipRepository
                .findByTeamIdAndStatusOrderByRequestedAtDescIdDesc(teamId, TeamMembershipStatus.APPROVED);
        Map<UUID, String> names = namesOf(memberships);
        return memberships.stream().map(m -> new TeamMemberResponse(m.getUserId(), names.get(m.getUserId()),
                team.getLeaderId().equals(m.getUserId()), m.getUserId().equals(team.getDeputyId()))).toList();
    }

    @Transactional(readOnly = true)
    public List<TeamApplicationSummaryResponse> getApplications(UUID userId, Long teamId, TeamMembershipStatus status) {
        Team team = getTeam(teamId);
        access.requireTeamLeader(team, userId);
        boolean open = getSpace(team.getSpaceId()).teamBuildingStatus(OffsetDateTime.now(clock)) == TeamBuildingStatus.OPEN;
        List<TeamMembership> memberships = teamMembershipRepository
                .findByTeamIdAndStatusOrderByRequestedAtDescIdDesc(teamId, status);
        Map<UUID, String> names = namesOf(memberships);
        Set<UUID> approved = new HashSet<>(teamMembershipRepository
                .findUserIdsBySpaceIdAndStatus(team.getSpaceId(), TeamMembershipStatus.APPROVED));
        return memberships.stream().map(m -> TeamApplicationSummaryResponse.from(m, names.get(m.getUserId()),
                m.getStatus() == TeamMembershipStatus.PENDING && open && !approved.contains(m.getUserId()))).toList();
    }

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
        Scope scope = scope(team, approved);
        TeamDeletionRequest request = deletionRequests.saveAndFlush(new TeamDeletionRequest(teamId, userId,
                OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS), team.getMembershipVersion(), scope.hash(), scope.taskCount(), scope.deliverableCount()));
        deletionConsents.saveAll(approved.stream()
                .map(member -> new TeamDeletionConsent(request.getId(), member.getUserId(), false, null)).toList());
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

    public void leaveTeam(UUID userId, Long teamId, UUID nextLeaderId) {
        Space space = lockTeamSpace(teamId);
        lifecycleGuard.lifecycle(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
        access.requireApprovedTeamMember(teamId, userId);
        requireMembershipUnlocked(space);
        List<TeamMembership> approved = approvedMemberships(teamId);
        if (approved.size() == 1) throw TeamException.lastMemberMustDeleteTeam();
        boolean leaderLeaving = team.getLeaderId().equals(userId);
        if (leaderLeaving) {
            if (nextLeaderId == null || nextLeaderId.equals(userId)
                    || approved.stream().noneMatch(member -> member.getUserId().equals(nextLeaderId))) {
                throw TeamException.invalidNextLeader();
            }
        } else if (nextLeaderId != null) {
            throw ApiException.invalidRequest();
        }
        requireNoLeaveDependencies(teamId, userId);
        if (leaderLeaving) team.transferLeadership(nextLeaderId);
        else team.clearDeputyIf(userId);
        teamMembershipRepository.deleteByTeamIdAndUserId(teamId, userId);
        team.incrementMembershipVersion();
        teamMembershipRepository.flush();
        activityLogs.record(userId, "TEAM_LEFT", "TEAM", teamId, Map.of("teamId", teamId),
                Map.of("teamId", teamId, "leaderId", team.getLeaderId()), OffsetDateTime.now(clock));
    }

    private void requireNoLeaveDependencies(Long teamId, UUID userId) {
        for (Task task : tasks.findByTeamIdOrderByCreatedAtDescIdDesc(teamId)) {
            boolean assigned = assignments.findByTaskIdOrderByIdAsc(task.getId()).stream()
                    .anyMatch(assignment -> assignment.getUserId().equals(userId));
            boolean reviewer = (task.getStatus() == TaskStatus.TODO || task.getStatus() == TaskStatus.IN_PROGRESS)
                    && userId.equals(task.getCompletionReviewerId());
            boolean pendingApproval = approvals.findByTaskIdOrderByRequestedAtDescIdDesc(task.getId()).stream()
                    .anyMatch(approval -> approval.getStatus() == ApprovalStatus.PENDING
                            && (userId.equals(approval.getRequesterId()) || userId.equals(approval.getReviewerId())));
            if (assigned || reviewer || pendingApproval) throw TeamException.leaveHasDependencies();
        }
        if (teamDeliverables(teamId).stream()
                .anyMatch(deliverable -> deliverable.getTaskId() == null && userId.equals(deliverable.getAuthorId()))) {
            throw TeamException.leaveHasDependencies();
        }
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
                        consent.isAgreed(), consent.getConsentedAt(), consent.getDecision())).toList());
        boolean current = isCurrent(request, team);
        int agreedCount = (int) consents.stream().filter(TeamDeletionConsent::isAgreed).count();
        TeamDeletionRequestStatus status = request.isCancelled() ? TeamDeletionRequestStatus.CANCELLED
                : !current ? TeamDeletionRequestStatus.INVALIDATED
                : agreedCount == consents.size() ? TeamDeletionRequestStatus.READY : TeamDeletionRequestStatus.PENDING;
        boolean canDelete = status == TeamDeletionRequestStatus.READY && team.getLeaderId().equals(callerId)
                && getSpace(team.getSpaceId()).getMembershipLockedAt() == null;
        TeamDeletionConsent callerConsent = consentByUser.get(callerId);
        return new TeamDeletionRequestResponse(request.getId(), request.getTeamId(), status, request.getVersion(),
                request.getRequestedBy(), request.getRequestedAt(), consents.size(), agreedCount,
                callerConsent != null && callerConsent.isAgreed(), canDelete, request.getTaskCount(),
                request.getDeliverableCount(), members, current);
    }

    private boolean isCurrent(TeamDeletionRequest request, Team team) {
        if (request.isCancelled() || request.isInvalidated()) return false;
        if (!request.getTargetMembershipVersion().equals(team.getMembershipVersion())) return false;
        return request.getScopeHash().equals(scope(team, approvedMemberships(team.getId())).hash());
    }

    private Scope scope(Team team, List<TeamMembership> approved) {
        List<Task> teamTasks = tasks.findByTeamIdOrderByCreatedAtDescIdDesc(team.getId());
        List<Deliverable> teamDeliverables = teamDeliverables(team.getId());
        String source = "members=" + approved.stream().map(TeamMembership::getUserId).map(UUID::toString).sorted()
                .collect(Collectors.joining(",")) + ";tasks=" + deletionRequests.findTaskDeletionScope(team.getId())
                + ";deliverables=" + teamDeliverables.stream()
                .map(deliverable -> deliverable.getId() + ":" + deliverable.getVersion()).collect(Collectors.joining(","));
        return new Scope(sha256(source), teamTasks.size(), teamDeliverables.size());
    }

    private List<Deliverable> teamDeliverables(Long teamId) {
        return deliverables.findByTeamIdOrderByCreatedAtDescIdDesc(teamId, Pageable.unpaged()).stream()
                .sorted(Comparator.comparing(Deliverable::getId)).toList();
    }

    private String sha256(String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest) result.append(String.format("%02x", value));
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
        }
    }

    private List<TeamMembership> approvedMemberships(Long teamId) {
        return teamMembershipRepository.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED);
    }

    private void requireMembershipUnlocked(Space space) {
        if (space.getMembershipLockedAt() != null) throw SpaceException.membershipLocked();
    }

    private record Scope(String hash, int taskCount, int deliverableCount) { }

    public record DeletionRequestCreation(TeamDeletionRequestResponse response, boolean created) { }

    private Map<UUID, String> namesOf(List<TeamMembership> memberships) {
        return users.findAllById(memberships.stream().map(TeamMembership::getUserId).toList()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
    }

    private boolean hasApprovedTeam(Long spaceId, UUID userId) {
        return teamMembershipRepository.existsBySpaceIdAndUserIdAndStatus(spaceId, userId, TeamMembershipStatus.APPROVED);
    }

    private void requireNoApprovedTeam(Long spaceId, UUID userId) {
        if (hasApprovedTeam(spaceId, userId)) throw TeamException.alreadyTeamMember();
    }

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
