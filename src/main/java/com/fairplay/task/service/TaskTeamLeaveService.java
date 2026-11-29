package com.fairplay.task.service;

import com.fairplay.briefing.service.BriefingEvents;
import com.fairplay.common.api.ApiException;
import com.fairplay.notification.NotificationEvents;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.task.repository.TaskWorkHistoryRepository;
import com.fairplay.team.dto.request.TeamLeaveRequest.Handoff;
import com.fairplay.team.exception.TeamException;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class TaskTeamLeaveService {
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final TaskWorkHistoryRepository taskWorkHistoryRepository;
    private final NotificationEvents notificationEvents;
    private final BriefingEvents briefingEvents;

    // 호출자가 팀 배타 잠금과 탈퇴 검증을 마친 트랜잭션 안에서 처리한다.
    public List<AssignmentAtLeave> processAssignments(UUID userId, Long teamId, List<UUID> approvedMemberIds,
                                                    UUID bulkRecipientId, List<Handoff> handoffs, LocalDateTime now) {
        List<Task> assignedTasks = taskRepository.findAssignedInTeam(teamId, userId);
        List<Task> handoffTasks = assignedTasks.stream().filter(task -> task.getStatus() != TaskStatus.DONE).toList();
        Map<Long, UUID> recipientIdsByTaskId = handoffs == null
                ? buildBulkRecipientIdsByTaskId(userId, bulkRecipientId, approvedMemberIds, handoffTasks)
                : validateTaskHandoffs(userId, approvedMemberIds, handoffTasks, handoffs);
        List<Long> completedTaskIds = assignedTasks.stream().filter(task -> task.getStatus() == TaskStatus.DONE)
                .map(Task::getId).toList();
        Map<Long, TaskAssignment> completedAssignmentsByTaskId = completedTaskIds.isEmpty() ? Map.of()
                : taskAssignmentRepository.findByTaskIdInAndUserId(completedTaskIds, userId).stream()
                        .collect(Collectors.toMap(TaskAssignment::getTaskId, Function.identity()));
        Map<Long, List<TaskAssignment>> handoffAssignmentsByTaskId = handoffTasks.isEmpty() ? Map.of()
                : taskAssignmentRepository.findByTaskIdInOrderByIdAsc(handoffTasks.stream().map(Task::getId).toList())
                        .stream().collect(Collectors.groupingBy(TaskAssignment::getTaskId));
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

        return assignmentsAtLeave;
    }

    private Map<Long, UUID> buildBulkRecipientIdsByTaskId(UUID userId, UUID recipientId,
                                                        List<UUID> approvedMemberIds, List<Task> assignedTasks) {
        if (assignedTasks.isEmpty()) {
            if (recipientId != null) throw TeamException.invalidHandoffRecipient();
            return Map.of();
        }
        if (recipientId == null) throw TeamException.leaveHasDependencies();
        requireEligibleRecipient(userId, recipientId, approvedMemberIds);
        return assignedTasks.stream().collect(Collectors.toMap(Task::getId, task -> recipientId));
    }

    private Map<Long, UUID> validateTaskHandoffs(UUID userId, List<UUID> approvedMemberIds,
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
            requireEligibleRecipient(userId, handoff.recipientId(), approvedMemberIds);
            recipientIdsByTaskId.put(task.getId(), handoff.recipientId());
        }
        return recipientIdsByTaskId;
    }

    private void requireEligibleRecipient(UUID userId, UUID recipientId, List<UUID> approvedMemberIds) {
        if (userId.equals(recipientId) || !approvedMemberIds.contains(recipientId)) {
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

    public record AssignmentAtLeave(Long taskId, TaskStatus status, int allocationPercent,
                                    String contributionDescription, LocalDateTime contributionUpdatedAt,
                                    UUID handedOffToUserId) { }
}
