package com.fairplay.team.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.briefing.service.BriefingEvents;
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
import com.fairplay.task.repository.TaskWorkHistoryRepository;
import com.fairplay.task.repository.TaskRepository.MemberOpenTaskCount;
import com.fairplay.team.dto.request.TeamLeaveRequest;
import com.fairplay.team.dto.request.TeamLeaveRequest.Handoff;
import com.fairplay.team.dto.response.TeamLeavePreviewResponse;
import com.fairplay.team.dto.response.TeamLeavePreviewResponse.BlockReason;
import com.fairplay.team.dto.response.TeamLeavePreviewResponse.HandoffTask;
import com.fairplay.team.dto.response.TeamLeavePreviewResponse.EligibleMember;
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
    private final TaskWorkHistoryRepository taskWorkHistoryRepository;
    private final BriefingEvents briefingEvents;
    private final UserRepository userRepository;
    private final NotificationEvents notificationEvents;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final MembershipAccess membershipAccess;
    private final SpaceRepository spaceRepository;
    private final ActivityLogService activityLogService;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TeamLeavePreviewResponse preview(UUID userId, Long teamId) {
        Team team = teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        Space space = spaceRepository.findById(team.getSpaceId()).orElseThrow(SpaceException::spaceNotFound);
        List<TeamMembership> remainingMembers = approvedMemberships(teamId).stream()
                .filter(member -> !member.getUserId().equals(userId)).toList();
        var assignedTasks = taskRepository.findAssignedForHandoff(teamId, userId);
        List<HandoffTask> handoffTasks = assignedTasks.stream().filter(task -> task.getStatus() != TaskStatus.DONE)
                .map(task -> new HandoffTask(task.getId(), task.getTitle(), task.getStatus(), task.getDueAt(),
                        task.getAllocationPercent(), task.getVersion())).toList();
        int completedTaskCount = assignedTasks.size() - handoffTasks.size();
        BlockReason blockReason = null;
        if (space.isMembershipLocked()) blockReason = BlockReason.MEMBERSHIP_LOCKED;
        else if (remainingMembers.isEmpty()) blockReason = BlockReason.LAST_MEMBER_MUST_DELETE_TEAM;
        Map<UUID, String> namesByUserId = userRepository.findAllById(remainingMembers.stream().map(TeamMembership::getUserId).toList())
                .stream().collect(Collectors.toMap(User::getId, User::getName));
        Map<UUID, Long> openTaskCountsByUserId = taskRepository.countOpenTasksByAssignee(teamId).stream()
                .collect(Collectors.toMap(MemberOpenTaskCount::getUserId, MemberOpenTaskCount::getOpenTaskCount));
        List<EligibleMember> eligibleMembers = remainingMembers.stream().map(membership -> {
            var member = TeamMemberResponse.from(team, membership, namesByUserId.get(membership.getUserId()));
            return new EligibleMember(member.userId(), member.name(), member.role(),
                    openTaskCountsByUserId.getOrDefault(member.userId(), 0L));
        }).toList();
        return new TeamLeavePreviewResponse(blockReason, team.getLeaderId().equals(userId),
                eligibleMembers, handoffTasks, completedTaskCount);
    }

    public void leaveTeam(UUID userId, Long teamId, UUID nextLeaderId, UUID handoffToUserId) {
        leave(userId, teamId, nextLeaderId, handoffToUserId, null);
    }

    public void leaveWithHandoffs(UUID userId, Long teamId, TeamLeaveRequest request) {
        leave(userId, teamId, request.nextLeaderId(), null, request.handoffs());
    }

    private void leave(UUID userId, Long teamId, UUID nextLeaderId, UUID bulkRecipientId, List<Handoff> handoffs) {
        Space space = lockTeamSpace(teamId);
        teamLifecycleGuard.acquireExclusiveTeamLock(teamId);
        Team team = teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        space.requireMembershipUnlocked();
        List<TeamMembership> approvedMembers = approvedMemberships(teamId);
        if (approvedMembers.size() == 1) throw TeamException.lastMemberMustDeleteTeam();
        requireValidNextLeader(team, userId, nextLeaderId, approvedMembers);

        List<Task> assignedTasks = taskRepository.findAssignedInTeam(teamId, userId);
        List<Task> handoffTasks = assignedTasks.stream().filter(task -> task.getStatus() != TaskStatus.DONE).toList();
        Map<Long, UUID> recipientIdsByTaskId = handoffs == null
                ? buildBulkRecipientIdsByTaskId(userId, bulkRecipientId, approvedMembers, handoffTasks)
                : validateTaskHandoffs(userId, approvedMembers, handoffTasks, handoffs);
        List<Long> completedTaskIds = assignedTasks.stream().filter(task -> task.getStatus() == TaskStatus.DONE)
                .map(Task::getId).toList();
        Map<Long, TaskAssignment> completedAssignmentsByTaskId = completedTaskIds.isEmpty() ? Map.of()
                : taskAssignmentRepository.findByTaskIdInAndUserId(completedTaskIds, userId).stream()
                        .collect(Collectors.toMap(TaskAssignment::getTaskId, Function.identity()));
        Map<Long, List<TaskAssignment>> handoffAssignmentsByTaskId = handoffTasks.isEmpty() ? Map.of()
                : taskAssignmentRepository.findByTaskIdInOrderByIdAsc(handoffTasks.stream().map(Task::getId).toList())
                        .stream().collect(Collectors.groupingBy(TaskAssignment::getTaskId));
        LocalDateTime now = LocalDateTime.now(clock);
        List<AssignmentAtLeave> assignmentsAtLeave = new ArrayList<>();
        for (Task task : assignedTasks) {
            if (task.getStatus() == TaskStatus.DONE) {
                TaskAssignment completedAssignment = completedAssignmentsByTaskId.get(task.getId());
                completedAssignment.recordTeamDeparture(now);
                assignmentsAtLeave.add(assignmentAtLeave(task, completedAssignment, null));
            } else {
                assignmentsAtLeave.add(handoff(task, handoffAssignmentsByTaskId.get(task.getId()),
                        userId, recipientIdsByTaskId.get(task.getId()), now));
            }
        }

        if (team.getLeaderId().equals(userId)) team.transferLeadership(nextLeaderId);
        teamMembershipRepository.deleteByTeamIdAndUserId(teamId, userId);
        team.incrementMembershipVersion();
        teamMembershipRepository.flush();
        activityLogService.record(userId, "TEAM_LEFT", "TEAM", teamId,
                Map.of("teamId", teamId, "assignments", assignmentsAtLeave),
                Map.of("teamId", teamId, "leaderId", team.getLeaderId()), now);
    }

    private Map<Long, UUID> buildBulkRecipientIdsByTaskId(UUID userId, UUID recipientId,
                                                        List<TeamMembership> approvedMembers, List<Task> assignedTasks) {
        if (assignedTasks.isEmpty()) {
            if (recipientId != null) throw TeamException.invalidHandoffRecipient();
            return Map.of();
        }
        if (recipientId == null) throw TeamException.leaveHasDependencies();
        requireEligibleRecipient(userId, recipientId, approvedMembers);
        return assignedTasks.stream().collect(Collectors.toMap(Task::getId, task -> recipientId));
    }

    private Map<Long, UUID> validateTaskHandoffs(UUID userId, List<TeamMembership> approvedMembers,
                                               List<Task> assignedTasks, List<Handoff> handoffs) {
        Map<Long, Handoff> handoffsByTaskId = new HashMap<>();
        for (Handoff handoff : handoffs) {
            if (handoffsByTaskId.putIfAbsent(handoff.taskId(), handoff) != null) throw ApiException.invalidRequest();
        }
        if (handoffsByTaskId.size() != assignedTasks.size()) throw TeamException.handoffTasksChanged();
        Map<Long, UUID> recipientIdsByTaskId = new HashMap<>();
        for (Task task : assignedTasks) {
            Handoff handoff = handoffsByTaskId.get(task.getId());
            if (handoff == null || !task.getVersion().equals(handoff.expectedVersion())) {
                throw TeamException.handoffTasksChanged();
            }
            requireEligibleRecipient(userId, handoff.recipientId(), approvedMembers);
            recipientIdsByTaskId.put(task.getId(), handoff.recipientId());
        }
        return recipientIdsByTaskId;
    }

    private void requireEligibleRecipient(UUID userId, UUID recipientId, List<TeamMembership> approvedMembers) {
        if (userId.equals(recipientId) || approvedMembers.stream().noneMatch(member -> member.getUserId().equals(recipientId))) {
            throw TeamException.invalidHandoffRecipient();
        }
    }

    private AssignmentAtLeave handoff(Task task, List<TaskAssignment> assignments,
                                      UUID userId, UUID recipientId, LocalDateTime now) {
        Map<UUID, TaskAssignment> assignmentsByUserId = assignments.stream()
                .collect(Collectors.toMap(TaskAssignment::getUserId, Function.identity()));
        TaskAssignment departingAssignment = assignmentsByUserId.get(userId);
        Map<UUID, Integer> previousAllocationByUserId = assignments.stream()
                .collect(Collectors.toMap(TaskAssignment::getUserId, TaskAssignment::getAllocationPercent));
        Map<UUID, Integer> updatedAllocationByUserId = new HashMap<>(previousAllocationByUserId);
        updatedAllocationByUserId.remove(userId);
        int recipientAllocationPercent = updatedAllocationByUserId.merge(
                recipientId, departingAssignment.getAllocationPercent(), Integer::sum);
        TaskAssignment recipientAssignment = assignmentsByUserId.get(recipientId);
        if (recipientAssignment == null) {
            taskAssignmentRepository.save(new TaskAssignment(task.getId(), recipientId, recipientAllocationPercent));
        } else {
            recipientAssignment.changeAllocation(recipientAllocationPercent);
        }
        taskAssignmentRepository.delete(departingAssignment);
        taskRepository.updateTaskVersionAndActivity(task.getId(), now, now);
        taskWorkHistoryRepository.record(task, updatedAllocationByUserId, now);
        notificationEvents.taskChanged(userId, task.getTeamId(), task.getId(),
                previousAllocationByUserId, updatedAllocationByUserId, false);
        briefingEvents.recordTaskAssigneesChanged(userId, task,
                previousAllocationByUserId, updatedAllocationByUserId, now);
        return assignmentAtLeave(task, departingAssignment, recipientId);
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
