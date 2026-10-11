package com.fairplay.team.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.repository.TaskApprovalRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.space.entity.Space;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TeamLeaveService {
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final TaskApprovalRepository taskApprovalRepository;
    private final DeliverableRepository deliverableRepository;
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
        else team.clearDeputyIf(userId);
        teamMembershipRepository.deleteByTeamIdAndUserId(teamId, userId);
        team.incrementMembershipVersion();
        teamMembershipRepository.flush();
        activityLogs.record(userId, "TEAM_LEFT", "TEAM", teamId, Map.of("teamId", teamId),
                Map.of("teamId", teamId, "leaderId", team.getLeaderId()), OffsetDateTime.now(clock));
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
        for (Task task : taskRepository.findByTeamIdOrderByCreatedAtDescIdDesc(teamId)) {
            boolean hasAssignment = hasTaskAssignment(task, userId);
            boolean isReviewer = isActiveCompletionReviewer(task, userId);
            boolean hasPendingApproval = hasPendingApproval(task, userId);
            if (hasAssignment || isReviewer || hasPendingApproval) throw TeamException.leaveHasDependencies();
        }
        if (teamDeliverables(teamId).stream()
                .anyMatch(deliverable -> deliverable.getTaskId() == null && userId.equals(deliverable.getAuthorId()))) {
            throw TeamException.leaveHasDependencies();
        }
    }

    private boolean hasTaskAssignment(Task task, UUID userId) {
        return taskAssignmentRepository.findByTaskIdOrderByIdAsc(task.getId()).stream()
                .anyMatch(assignment -> assignment.getUserId().equals(userId));
    }

    private boolean isActiveCompletionReviewer(Task task, UUID userId) {
        return (task.getStatus() == TaskStatus.TODO || task.getStatus() == TaskStatus.IN_PROGRESS)
                && userId.equals(task.getCompletionReviewerId());
    }

    private boolean hasPendingApproval(Task task, UUID userId) {
        return taskApprovalRepository.findByTaskIdOrderByRequestedAtDescIdDesc(task.getId()).stream()
                .anyMatch(approval -> approval.getStatus() == ApprovalStatus.PENDING
                        && (userId.equals(approval.getRequesterId()) || userId.equals(approval.getReviewerId())));
    }

    private List<Deliverable> teamDeliverables(Long teamId) {
        return deliverableRepository.findByTeamIdOrderByCreatedAtDescIdDesc(teamId, Pageable.unpaged()).stream()
                .sorted(Comparator.comparing(Deliverable::getId)).toList();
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
