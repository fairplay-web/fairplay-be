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
    private final TaskRepository tasks;
    private final TaskAssignmentRepository assignments;
    private final TaskApprovalRepository approvals;
    private final DeliverableRepository deliverables;
    private final TeamLifecycleGuard lifecycleGuard;
    private final MembershipAccess access;
    private final SpaceRepository spaces;
    private final ActivityLogService activityLogs;
    private final Clock clock;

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

    private Space lockTeamSpace(Long teamId) {
        return lockSpace(teamRepository.findSpaceIdById(teamId).orElseThrow(TeamException::teamNotFound));
    }

    private Space lockSpace(Long spaceId) {
        return spaces.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

}
