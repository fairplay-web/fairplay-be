package com.fairplay.task.service;

import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import java.util.Collection;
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
public class TaskService {
    private static final Set<Integer> ALLOWED_WEIGHTS = Set.of(1, 2, 3, 5, 8);

    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final TeamMembershipRepository teamMembershipRepository;

    @Transactional(readOnly = true)
    public List<TaskWithAssignments> getTasks(UUID userId, Long teamId) {
        validateApprovedTeamMember(teamId, userId);
        List<Task> tasks = taskRepository.findByTeamIdOrderByCreatedAtDesc(teamId);
        if (tasks.isEmpty()) {
            return List.of();
        }
        Map<Long, List<TaskAssignment>> assignmentsByTaskId = taskAssignmentRepository.findByTaskIdInOrderByIdAsc(
                        tasks.stream().map(Task::getId).toList())
                .stream()
                .collect(Collectors.groupingBy(TaskAssignment::getTaskId));

        return tasks.stream()
                .map(task -> new TaskWithAssignments(task,
                        assignmentsByTaskId.getOrDefault(task.getId(), List.of())))
                .toList();
    }

    public TaskWithAssignments createTask(UUID userId, Long teamId, CreateTaskRequest request) {
        validateApprovedTeamMember(teamId, userId);
        validateWeight(request.weight());
        validateAssignees(teamId, request.assignees());

        Task task = taskRepository.save(new Task(
                teamId, request.title(), request.description(), request.weight(), request.dueAt()));
        List<TaskAssignment> assignments = saveAssignments(task.getId(), request.assignees());
        return new TaskWithAssignments(task, assignments);
    }

    public TaskWithAssignments updateTask(UUID userId, Long taskId, UpdateTaskRequest request) {
        if (request.hasNoChanges()) {
            throw TaskException.noChanges();
        }

        Task task = taskRepository.findById(taskId).orElseThrow(TaskException::notFound);
        validateApprovedTeamMember(task.getTeamId(), userId);
        if (request.weight() != null) {
            validateWeight(request.weight());
        }
        if (request.status() != null && request.status() != TaskStatus.TODO
                && request.status() != TaskStatus.IN_PROGRESS) {
            throw TaskException.invalidStatus();
        }
        if (request.assignees() != null) {
            validateAssignees(task.getTeamId(), request.assignees());
        }

        task.update(request.title(), request.description(), request.weight(), request.dueAt(), request.status());
        Task savedTask = taskRepository.saveAndFlush(task);
        List<TaskAssignment> assignments = request.assignees() == null
                ? taskAssignmentRepository.findByTaskIdOrderByIdAsc(taskId)
                : replaceAssignments(taskId, request.assignees());

        return new TaskWithAssignments(savedTask, assignments);
    }

    private void validateApprovedTeamMember(Long teamId, UUID userId) {
        if (!teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(
                teamId, userId, TeamMembershipStatus.APPROVED)) {
            throw TaskException.forbidden();
        }
    }

    private void validateWeight(int weight) {
        if (!ALLOWED_WEIGHTS.contains(weight)) {
            throw TaskException.invalidWeight();
        }
    }

    private void validateAssignees(Long teamId, List<TaskAssigneeRequest> assignees) {
        Set<UUID> userIds = new HashSet<>();
        int allocationTotal = 0;
        for (TaskAssigneeRequest assignee : assignees) {
            if (!userIds.add(assignee.userId()) || assignee.allocationPercent() < 1
                    || assignee.allocationPercent() > 100
                    || !teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(
                    teamId, assignee.userId(), TeamMembershipStatus.APPROVED)) {
                throw TaskException.invalidAssignees();
            }
            allocationTotal += assignee.allocationPercent();
        }
        if (allocationTotal != 100) {
            throw TaskException.invalidAssignees();
        }
    }

    private List<TaskAssignment> replaceAssignments(Long taskId, List<TaskAssigneeRequest> assignees) {
        taskAssignmentRepository.deleteByTaskId(taskId);
        return saveAssignments(taskId, assignees);
    }

    private List<TaskAssignment> saveAssignments(Long taskId, Collection<TaskAssigneeRequest> assignees) {
        return taskAssignmentRepository.saveAll(assignees.stream()
                .map(assignee -> new TaskAssignment(taskId, assignee.userId(), assignee.allocationPercent()))
                .toList());
    }

    public record TaskWithAssignments(Task task, List<TaskAssignment> assignments) {
    }
}
