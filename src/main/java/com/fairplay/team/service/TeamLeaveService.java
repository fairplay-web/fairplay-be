package com.fairplay.team.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.notification.NotificationEvents;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.dto.response.TeamLeavePreviewResponse;
import com.fairplay.team.dto.response.TeamLeavePreviewResponse.BlockReason;
import com.fairplay.team.dto.response.TeamLeavePreviewResponse.HandoffTask;
import com.fairplay.team.dto.response.TeamMemberResponse;
import com.fairplay.space.entity.Space;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TeamLeaveService {
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final UserRepository userRepository;
    private final NotificationEvents notifications;
    private final TeamLifecycleGuard lifecycleGuard;
    private final MembershipAccess membershipAccess;
    private final SpaceRepository spaceRepository;
    private final ActivityLogService activityLogs;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TeamLeavePreviewResponse preview(UUID userId, Long teamId) {
        Team team = teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        Space space = spaceRepository.findById(team.getSpaceId()).orElseThrow(SpaceException::spaceNotFound);
        List<TeamMembership> remaining = approvedMemberships(teamId).stream()
                .filter(member -> !member.getUserId().equals(userId)).toList();
        List<Task> assigned = taskRepository.findAssignedInTeam(teamId, userId);
        List<HandoffTask> handoffTasks = assigned.stream().filter(task -> task.getStatus() != TaskStatus.DONE)
                .map(task -> new HandoffTask(task.getId(), task.getTitle(), task.getStatus())).toList();
        int completedCount = assigned.size() - handoffTasks.size();
        BlockReason blockReason = null;
        if (space.isMembershipLocked()) blockReason = BlockReason.MEMBERSHIP_LOCKED;
        else if (remaining.isEmpty()) blockReason = BlockReason.LAST_MEMBER_MUST_DELETE_TEAM;
        Map<UUID, String> names = userRepository.findAllById(remaining.stream().map(TeamMembership::getUserId).toList())
                .stream().collect(Collectors.toMap(User::getId, User::getName));
        List<TeamMemberResponse> eligibleMembers = remaining.stream()
                .map(member -> TeamMemberResponse.from(team, member, names.get(member.getUserId()))).toList();
        return new TeamLeavePreviewResponse(blockReason, team.getLeaderId().equals(userId),
                eligibleMembers, handoffTasks, completedCount);
    }

    public void leaveTeam(UUID userId, Long teamId, UUID nextLeaderId) {
        leaveTeam(userId, teamId, nextLeaderId, null);
    }

    public void leaveTeam(UUID userId, Long teamId, UUID nextLeaderId, UUID handoffToUserId) {
        Space space = lockTeamSpace(teamId);
        lifecycleGuard.lifecycle(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        space.requireMembershipUnlocked();
        List<TeamMembership> approvedMembers = approvedMemberships(teamId);
        if (approvedMembers.size() == 1) throw TeamException.lastMemberMustDeleteTeam();
        requireValidNextLeader(team, userId, nextLeaderId, approvedMembers);

        List<Task> assigned = taskRepository.findAssignedInTeam(teamId, userId);
        List<Task> handoffTasks = assigned.stream().filter(task -> task.getStatus() != TaskStatus.DONE).toList();
        requireHandoffRecipient(userId, handoffToUserId, approvedMembers, handoffTasks);
        LocalDateTime now = LocalDateTime.now(clock);
        List<AssignmentAtLeave> assignmentsAtLeave = new ArrayList<>();
        for (Task task : assigned) {
            if (task.getStatus() == TaskStatus.DONE) {
                TaskAssignment completed = taskAssignmentRepository.findByTaskIdAndUserId(task.getId(), userId)
                        .orElseThrow();
                completed.recordTeamDeparture(now);
                assignmentsAtLeave.add(assignmentAtLeave(task, completed, null));
            } else {
                assignmentsAtLeave.add(handoff(task, userId, handoffToUserId, now));
            }
        }

        if (team.getLeaderId().equals(userId)) team.transferLeadership(nextLeaderId);
        teamMembershipRepository.deleteByTeamIdAndUserId(teamId, userId);
        team.incrementMembershipVersion();
        teamMembershipRepository.flush();
        activityLogs.record(userId, "TEAM_LEFT", "TEAM", teamId,
                Map.of("teamId", teamId, "assignments", assignmentsAtLeave),
                Map.of("teamId", teamId, "leaderId", team.getLeaderId()), now);
    }

    private void requireHandoffRecipient(UUID userId, UUID recipientId, List<TeamMembership> approvedMembers,
                                         List<Task> assigned) {
        if (assigned.isEmpty()) {
            if (recipientId != null) throw TeamException.invalidHandoffRecipient();
            return;
        }
        if (recipientId == null) throw TeamException.leaveHasDependencies();
        if (userId.equals(recipientId) || approvedMembers.stream().noneMatch(member -> member.getUserId().equals(recipientId))) {
            throw TeamException.invalidHandoffRecipient();
        }
    }

    private AssignmentAtLeave handoff(Task task, UUID userId, UUID recipientId, LocalDateTime now) {
        List<TaskAssignment> assignments = taskAssignmentRepository.findByTaskIdOrderByIdAsc(task.getId());
        Map<UUID, TaskAssignment> byUser = assignments.stream()
                .collect(Collectors.toMap(TaskAssignment::getUserId, Function.identity()));
        TaskAssignment departing = byUser.get(userId);
        Map<UUID, Integer> before = assignments.stream()
                .collect(Collectors.toMap(TaskAssignment::getUserId, TaskAssignment::getAllocationPercent));
        Map<UUID, Integer> after = new HashMap<>(before);
        after.remove(userId);
        int recipientAllocation = after.merge(recipientId, departing.getAllocationPercent(), Integer::sum);
        TaskAssignment recipient = byUser.get(recipientId);
        if (recipient == null) taskAssignmentRepository.save(new TaskAssignment(task.getId(), recipientId, recipientAllocation));
        else recipient.changeAllocation(recipientAllocation);
        taskAssignmentRepository.delete(departing);
        taskRepository.updateTaskVersionAndActivity(task.getId(), now, now);
        notifications.taskChanged(userId, task.getTeamId(), task.getId(), before, after, false);
        return assignmentAtLeave(task, departing, recipientId);
    }

    private AssignmentAtLeave assignmentAtLeave(Task task, TaskAssignment assignment, UUID recipientId) {
        return new AssignmentAtLeave(task.getId(), task.getStatus(), assignment.getAllocationPercent(),
                assignment.getContributionDescription(), assignment.getContributionUpdatedAt(), recipientId);
    }

    private record AssignmentAtLeave(Long taskId, TaskStatus status, int allocationPercent,
                                     String contributionDescription, LocalDateTime contributionUpdatedAt,
                                     UUID handedOffToUserId) { }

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

    private List<TeamMembership> approvedMemberships(Long teamId) {
        return teamMembershipRepository.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED);
    }

    private Space lockTeamSpace(Long teamId) {
        return lockSpace(teamRepository.findSpaceIdById(teamId).orElseThrow(TeamException::teamNotFound));
    }

    private Space lockSpace(Long spaceId) {
        return spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }
}
