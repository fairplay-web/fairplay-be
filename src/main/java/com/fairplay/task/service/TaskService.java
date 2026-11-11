package com.fairplay.task.service;

import com.fairplay.briefing.service.BriefingEvents;
import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.task.dto.response.TaskDetailResponse.DelayReason;
import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.notification.NotificationEvents;
import com.fairplay.ai.repository.TaskAiReviewRepository;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.response.TaskContributionResponse;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.dto.response.TaskAssigneeResponse;
import com.fairplay.task.dto.response.TaskDetailResponse;
import com.fairplay.task.dto.response.TaskDetailResponse.DeliverableSummary;
import com.fairplay.task.dto.response.TaskDetailResponse.TaskContribution;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.task.repository.TaskWorkHistoryRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TaskService {
    private final MembershipAccess membershipAccess;
    private final UserRepository userRepository;
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final TaskWorkHistoryRepository workHistory;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamRepository teamRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final ActivityLogService activityLogs;
    private final Clock clock;
    private final DeliverableRepository deliverableRepository;
    private final DeliverableService deliverableService;
    private final TeamLifecycleGuard lifecycleGuard;
    private final TaskAiReviewRepository aiReviewRepository;
    private final EvaluationWorkGuard evaluationWorkGuard;
    private final NotificationEvents notifications;
    private final BriefingEvents briefingEvents;

    @Transactional(readOnly = true)
    public List<TaskResponse> getTasks(UUID userId, Long teamId) {
        TeamContext teamContext = loadTeamContext(teamId);
        requireTaskReadPermission(userId, teamContext.team());
        List<Task> boardTasks = taskRepository.findByTeamIdOrderByCreatedAtDescIdDesc(teamId);
        if (boardTasks.isEmpty()) return List.of();
        Map<Long, List<TaskAssignment>> assignmentsByTaskId = taskAssignmentRepository.findByTaskIdInOrderByIdAsc(
                boardTasks.stream().map(Task::getId).toList()).stream()
                .collect(Collectors.groupingBy(TaskAssignment::getTaskId));
        return boardTasks.stream().map(task -> buildTaskResponse(task, assignmentsByTaskId.getOrDefault(task.getId(), List.of()), userId, teamContext))
                .toList();
    }

    @Transactional(readOnly = true)
    public TaskDetailResponse getTask(UUID userId, Long taskId) {
        Task task = getExistingTask(taskId);
        TeamContext teamContext = loadTeamContext(task.getTeamId());
        requireTaskReadPermission(userId, teamContext.team());
        List<TaskAssignment> current = taskAssignments(taskId);
        return new TaskDetailResponse(buildTaskResponse(task, current, userId, teamContext),
                deliverableRepository.findByTaskIdOrderByIdAsc(taskId).stream().map(DeliverableSummary::from).toList(),
                current.stream().sorted(Comparator.comparing(assignment -> assignment.getUserId().toString()))
                        .map(TaskContribution::from).toList(), buildDelayReasonResponse(task));
    }

    private DelayReason buildDelayReasonResponse(Task task) {
        if (task.getDelayReason() == null) return null;
        String authorName = task.getDelayReasonAuthorId() == null ? null : userRepository.findById(task.getDelayReasonAuthorId())
                .map(User::getName).orElse(null);
        return new DelayReason(task.getDelayReason(), task.getDelayReasonAuthorId(), authorName, task.getDelayReasonUpdatedAt());
    }

    private void requireTaskReadPermission(UUID userId, Team team) {
        if (spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), userId, SpaceMemberRole.MANAGER)) return;
        membershipAccess.requireApprovedTeamMember(team.getId(), userId);
    }

    public TaskContributionResponse updateContribution(UUID userId, Long taskId, UpdateTaskContributionRequest request) {
        LockedTask locked = lockTask(taskId);
        Task task = locked.task();
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        evaluationWorkGuard.requireWorkOpen(task.getTeamId());
        TaskAssignment assignment = taskAssignments(taskId).stream()
                .filter(current -> current.getUserId().equals(userId)).findFirst().orElseThrow(ApiException::forbidden);
        requireVersion(task, request.getExpectedVersion());
        requireMutable(task);
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (locked.teamContext().approvedMemberIds().size() < 2) throw TaskException.insufficientTeamMembers();
        if (!request.isValidDescription()) throw ApiException.invalidRequest();
        LocalDateTime now = LocalDateTime.now(clock);
        boolean hasActualChange = assignment.reviseContribution(request.getContributionDescription(), now);
        if (taskRepository.updateContributionVersion(taskId, now, hasActualChange ? now : task.getLastActivityAt(),
                request.getExpectedVersion()) != 1) throw TaskException.versionConflict();
        Task updated = getExistingTask(taskId);
        activityLogs.record(userId, "TASK_CONTRIBUTION_UPDATED", "TASK", taskId, Map.of(),
                Map.of("taskId", taskId, "userId", userId, "changedField", "contributionDescription"), now);
        return TaskContributionResponse.from(assignment, updated.getVersion());
    }

    public TaskResponse createTask(UUID userId, Long teamId, CreateTaskRequest request) {
        lifecycleGuard.work(teamId);
        TeamContext teamContext = loadTeamContext(teamId);
        requireTaskCreationAllowed(userId, teamId, teamContext);
        int weight = Task.calculateWeightFromEstimatedMinutes(request.estimatedMinutes());
        validateSchedule(request.startAt(), request.dueAt());
        validateAssignees(teamContext, request.assignees());
        LocalDateTime now = LocalDateTime.now(clock);
        Task task = taskRepository.save(new Task(teamId, request.title(), request.description(), weight,
                request.startAt(), request.dueAt(), now));
        List<TaskAssignment> saved = saveAssignments(task.getId(), request.assignees());
        Map<UUID, Integer> allocations = allocationByUserId(saved);
        workHistory.record(task, allocations, now);
        notifications.taskChanged(userId, teamId, task.getId(), Map.of(), allocations, false);
        briefingEvents.recordTaskCreated(userId, task, allocations);
        return buildTaskResponse(task, saved, userId, teamContext);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<TaskAssigneeResponse> recommendAssignees(UUID userId, Long teamId, int count) {
        TeamContext teamContext = loadTeamContext(teamId);
        requireTaskCreationAllowed(userId, teamId, teamContext);
        if (count < 1 || count > 100 || count > teamContext.approvedMemberIds().size()) throw ApiException.invalidRequest();
        List<UUID> selected = taskRepository.findLeastAssignedMemberIds(teamId, count);
        var recommendations = new ArrayList<TaskAssigneeResponse>();
        for (int index = 0; index < selected.size(); index++) {
            recommendations.add(new TaskAssigneeResponse(selected.get(index), 100 / count + (index < 100 % count ? 1 : 0)));
        }
        return recommendations;
    }

    private void requireTaskCreationAllowed(UUID userId, Long teamId, TeamContext teamContext) {
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        evaluationWorkGuard.requireWorkOpen(teamId);
        lifecycleGuard.requireWorkUnlocked(teamId);
        if (teamContext.approvedMemberIds().size() < 2) throw TaskException.insufficientTeamMembers();
    }

    public TaskResponse updateTask(UUID userId, Long taskId, UpdateTaskRequest request) {
        LockedTask locked = lockTask(taskId);
        Task task = locked.task();
        TeamContext teamContext = locked.teamContext();
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        evaluationWorkGuard.requireWorkOpen(task.getTeamId());
        List<TaskAssignment> previous = taskAssignments(taskId);
        boolean revisingWithDepartedAssignees = task.getStatus() == TaskStatus.DONE
                && request.getStatus() == TaskStatus.REVISING
                && previous.stream().anyMatch(assignment -> !teamContext.approvedMemberIds().contains(assignment.getUserId()));
        requireTaskUpdatePermission(userId, teamContext.team(), request, previous, revisingWithDepartedAssignees);
        validateTaskUpdate(task, teamContext, request, revisingWithDepartedAssignees);

        Map<UUID, Integer> previousAllocation = allocationByUserId(previous);
        LocalDateTime previousDueAt = task.getDueAt();
        TaskStatus previousStatus = task.getStatus();
        Map<String, Object> before = taskSnapshot(task, previous);
        LocalDateTime now = LocalDateTime.now(clock);
        validateScheduleUpdate(task, request);
        validateDelayReasonUpdate(task, request, now);
        TaskUpdateValues proposedValues = TaskUpdateValues.from(task, request, userId, now);
        validateSchedule(proposedValues.startAt(), proposedValues.dueAt());
        Map<UUID, Integer> proposedAllocationByUserId = request.getAssignees() == null ? allocationByUserId(previous)
                : request.getAssignees().stream().collect(Collectors.toMap(
                        TaskAssigneeRequest::userId, TaskAssigneeRequest::allocationPercent));
        boolean hasActualChanges = proposedValues.hasChangesFrom(task) || !proposedAllocationByUserId.equals(allocationByUserId(previous));
        boolean hasReviewInputChanges = !Objects.equals(task.getTitle(), proposedValues.title())
                || !Objects.equals(task.getDescription(), proposedValues.description());
        if (proposedValues.status() == TaskStatus.DONE) requireCompletionReady(task, previous, proposedValues.delayReason(), now);
        persistTaskUpdate(task, request.getExpectedVersion(), proposedValues, hasActualChanges, now);
        List<TaskAssignment> current = request.getAssignees() == null ? previous : replaceAssignments(taskId, request.getAssignees());
        if (hasReviewInputChanges) aiReviewRepository.invalidateCurrentInput(taskId, now);
        Task updated = getExistingTask(taskId);
        if (previousStatus != updated.getStatus() || !previousDueAt.equals(updated.getDueAt())
                || task.getWeight() != updated.getWeight() || !previousAllocation.equals(proposedAllocationByUserId)) {
            workHistory.record(updated, proposedAllocationByUserId, now);
        }
        recordChanges(userId, "TASK_UPDATED", taskId, before, taskSnapshot(updated, current), now);
        notifications.taskChanged(userId, task.getTeamId(), taskId, previousAllocation, proposedAllocationByUserId,
                !previousDueAt.equals(updated.getDueAt()));
        briefingEvents.recordTaskStatusChanged(userId, updated, previousStatus, now);
        briefingEvents.recordTaskDueChanged(userId, updated, previousDueAt, now);
        briefingEvents.recordTaskAssigneesChanged(userId, updated, previousAllocation, proposedAllocationByUserId, now);
        notifications.taskStatusChanged(userId, task.getTeamId(), taskId, previousStatus, updated.getStatus(),
                proposedAllocationByUserId.keySet());
        return buildTaskResponse(updated, current, userId, teamContext);
    }

    private void requireTaskUpdatePermission(UUID userId, Team team, UpdateTaskRequest request,
                                             List<TaskAssignment> previousAssignments,
                                             boolean revisingWithDepartedAssignees) {
        boolean isCurrentAssignee = assigneeIds(previousAssignments).contains(userId);
        if (request.getDelayReason() != null && !isCurrentAssignee) throw ApiException.forbidden();
        if (request.changesDetails() && !isCurrentAssignee) requireTeamEditor(team, userId);
        if (request.getStatus() != null && !isCurrentAssignee
                && !(revisingWithDepartedAssignees && team.getLeaderId().equals(userId))) throw ApiException.forbidden();
    }

    private void validateTaskUpdate(Task task, TeamContext teamContext, UpdateTaskRequest request,
                                    boolean revisingWithDepartedAssignees) {
        requireVersion(task, request.getExpectedVersion());
        if (request.hasNoChanges()) throw TaskException.noChanges();
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (teamContext.approvedMemberIds().size() < 2) throw TaskException.insufficientTeamMembers();
        validateStatusChange(task, request, revisingWithDepartedAssignees);
        if (request.getAssignees() != null) validateAssignees(teamContext, request.getAssignees());
    }

    private void validateStatusChange(Task task, UpdateTaskRequest request, boolean revisingWithDepartedAssignees) {
        TaskStatus target = request.getStatus();
        if (target == null) {
            requireMutable(task);
            return;
        }
        if (!task.getStatus().canChangeTo(target)) throw ApiException.invalidRequest();
        boolean completionOrRevision = target == TaskStatus.DONE || task.getStatus() == TaskStatus.DONE;
        if (revisingWithDepartedAssignees) {
            if (request.changesContent()) throw ApiException.invalidRequest();
            if (request.getAssignees() == null) throw TaskException.invalidAssignees();
        } else if (completionOrRevision && request.changesDetails()) {
            throw ApiException.invalidRequest();
        }
    }

    private void validateScheduleUpdate(Task task, UpdateTaskRequest request) {
        boolean changesSchedule = (request.getStartAt() != null && !request.getStartAt().equals(task.getStartAt()))
                || (request.getDueAt() != null && !request.getDueAt().equals(task.getDueAt()));
        if (changesSchedule && task.getStatus() != TaskStatus.TODO) throw TaskException.scheduleLocked();
    }

    private void validateDelayReasonUpdate(Task task, UpdateTaskRequest request, LocalDateTime now) {
        if (request.getDelayReason() == null) return;
        if (!task.getStatus().canComplete() || !task.getDueAt().isBefore(now)) throw TaskException.delayReasonNotAllowed();
        String reason = request.getDelayReason().strip();
        if (reason.isBlank() || reason.length() > 500) throw ApiException.invalidRequest();
    }

    private void requireCompletionReady(Task task, List<TaskAssignment> assignments, String delayReason, LocalDateTime now) {
        if (!task.getStatus().canComplete()) throw ApiException.invalidRequest();
        if (assignments.stream().anyMatch(assignment -> assignment.getContributionDescription() == null)) {
            throw TaskException.contributionRequired();
        }
        if (!deliverableRepository.existsByTaskId(task.getId())) throw TaskException.deliverableRequired();
        if (task.getDueAt().isBefore(now) && delayReason == null) throw TaskException.delayReasonRequired();
    }

    private void persistTaskUpdate(Task task, Long expectedVersion, TaskUpdateValues proposedValues,
                                   boolean hasActualChanges, LocalDateTime now) {
        if (taskRepository.updateTask(task.getId(), proposedValues.title(), proposedValues.description(), proposedValues.weight(),
                proposedValues.startAt(), proposedValues.dueAt(), proposedValues.status().name(),
                proposedValues.status() == TaskStatus.DONE ? now : null, now,
                hasActualChanges ? now : task.getLastActivityAt(), expectedVersion, proposedValues.delayReason(),
                proposedValues.delayReasonAuthorId(), proposedValues.delayReasonUpdatedAt()) != 1) {
            throw TaskException.versionConflict();
        }
    }

    public void deleteTask(UUID userId, Long taskId, Long expectedVersion) {
        LockedTask locked = lockTask(taskId);
        Task task = locked.task();
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        evaluationWorkGuard.requireWorkOpen(task.getTeamId());
        requireTeamEditor(locked.teamContext().team(), userId);
        requireVersion(task, expectedVersion);
        requireMutable(task);
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        workHistory.recordDeletion(task, LocalDateTime.now(clock));
        notifications.cancelTask(taskId);
        deliverableService.deleteForTask(task);
        taskRepository.delete(task);
        taskRepository.flush();
    }

    private LockedTask lockTask(Long taskId) {
        lifecycleGuard.workForTask(taskId);
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        return new LockedTask(task, loadTeamContext(task.getTeamId()));
    }

    private TeamContext loadTeamContext(Long teamId) {
        Team team = teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
        Set<UUID> approvedMemberIds = teamMembershipRepository.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED).stream()
                .map(TeamMembership::getUserId).collect(Collectors.toSet());
        return new TeamContext(team, approvedMemberIds);
    }

    private TaskResponse buildTaskResponse(Task task, List<TaskAssignment> current, UUID userId, TeamContext teamContext) {
        CompletionBlockReason reason = findCompletionBlockReason(task, current, userId, teamContext);
        return TaskResponse.from(task, current.stream().map(TaskAssigneeResponse::from).toList(), reason);
    }

    private CompletionBlockReason findCompletionBlockReason(Task task, List<TaskAssignment> current,
                                                            UUID userId, TeamContext teamContext) {
        Set<UUID> assigneeUserIds = assigneeIds(current);
        if (!assigneeUserIds.contains(userId)) return CompletionBlockReason.NOT_ASSIGNEE;
        if (evaluationWorkGuard.isWorkClosed(task.getTeamId())) return CompletionBlockReason.WORK_PERIOD_CLOSED;
        if (!task.getStatus().canComplete()) return CompletionBlockReason.INVALID_TASK_STATE;
        if (teamContext.approvedMemberIds().size() < 2) return CompletionBlockReason.INSUFFICIENT_TEAM_MEMBERS;
        if (current.stream().anyMatch(assignment -> assignment.getContributionDescription() == null)) {
            return CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED;
        }
        if (!deliverableRepository.existsByTaskId(task.getId())) return CompletionBlockReason.DELIVERABLE_REQUIRED;
        if (task.getDueAt().isBefore(LocalDateTime.now(clock)) && task.getDelayReason() == null) return CompletionBlockReason.DELAY_REASON_REQUIRED;
        return null;
    }

    private void requireTeamEditor(Team team, UUID userId) {
        if (!team.getLeaderId().equals(userId)) throw ApiException.forbidden();
    }

    private void requireVersion(Task task, Long expectedVersion) {
        if (!task.getVersion().equals(expectedVersion)) throw TaskException.versionConflict();
    }

    private void requireMutable(Task task) {
        if (!task.getStatus().isEditable()) throw TaskException.locked();
    }

    private void validateAssignees(TeamContext teamContext, List<TaskAssigneeRequest> requested) {
        Set<UUID> uniqueAssigneeIds = new HashSet<>();
        int totalAllocationPercent = 0;
        for (TaskAssigneeRequest assignee : requested) {
            if (!uniqueAssigneeIds.add(assignee.userId()) || assignee.allocationPercent() < 1 || assignee.allocationPercent() > 100
                    || !teamContext.approvedMemberIds().contains(assignee.userId())) throw TaskException.invalidAssignees();
            totalAllocationPercent += assignee.allocationPercent();
        }
        if (totalAllocationPercent != 100) throw TaskException.invalidAssignees();
    }

    private Task getExistingTask(Long taskId) {
        return taskRepository.findById(taskId).orElseThrow(TaskException::notFound);
    }

    private List<TaskAssignment> taskAssignments(Long taskId) {
        return taskAssignmentRepository.findByTaskIdOrderByIdAsc(taskId);
    }

    private Set<UUID> assigneeIds(List<TaskAssignment> current) {
        return current.stream().map(TaskAssignment::getUserId).collect(Collectors.toSet());
    }

    private Map<UUID, Integer> allocationByUserId(List<TaskAssignment> current) {
        return current.stream().collect(Collectors.toMap(TaskAssignment::getUserId, TaskAssignment::getAllocationPercent));
    }

    private List<TaskAssignment> replaceAssignments(Long taskId, List<TaskAssigneeRequest> requested) {
        List<TaskAssignment> previous = taskAssignments(taskId);
        Map<UUID, TaskAssignment> assignmentsByUserId = previous.stream().collect(Collectors.toMap(TaskAssignment::getUserId, assignment -> assignment));
        Set<UUID> retainedUserIds = requested.stream().map(TaskAssigneeRequest::userId).collect(Collectors.toSet());
        taskAssignmentRepository.deleteAll(previous.stream().filter(assignment -> !retainedUserIds.contains(assignment.getUserId())).toList());
        taskAssignmentRepository.flush();
        return taskAssignmentRepository.saveAll(requested.stream().map(assignee -> {
            TaskAssignment assignment = assignmentsByUserId.get(assignee.userId());
            if (assignment == null) return new TaskAssignment(taskId, assignee.userId(), assignee.allocationPercent());
            assignment.changeAllocation(assignee.allocationPercent());
            return assignment;
        }).toList());
    }

    private List<TaskAssignment> saveAssignments(Long taskId, Collection<TaskAssigneeRequest> requested) {
        return taskAssignmentRepository.saveAll(requested.stream()
                .map(assignee -> new TaskAssignment(taskId, assignee.userId(), assignee.allocationPercent())).toList());
    }

    private Map<String, Object> taskSnapshot(Task task, List<TaskAssignment> current) {
        Map<String, Object> result = new HashMap<>();
        result.put("taskId", task.getId());
        result.put("teamId", task.getTeamId());
        result.put("version", task.getVersion());
        result.put("title", task.getTitle());
        result.put("description", task.getDescription());
        result.put("weight", task.getWeight());
        result.put("estimatedMinutes", task.getEstimatedMinutes());
        result.put("dueAt", task.getDueAt());
        result.put("startAt", task.getStartAt());
        result.put("status", task.getStatus());
        result.put("completedAt", task.getCompletedAt());
        result.put("delayReason", task.getDelayReason());
        result.put("delayReasonAuthorId", task.getDelayReasonAuthorId());
        result.put("delayReasonUpdatedAt", task.getDelayReasonUpdatedAt());
        result.put("assignees", allocationByUserId(current));
        result.put("updatedAt", task.getUpdatedAt());
        result.put("lastActivityAt", task.getLastActivityAt());
        return result;
    }

    private void recordChanges(UUID actorId, String action, Long taskId, Map<String, Object> previousSnapshot,
                               Map<String, Object> currentSnapshot, LocalDateTime now) {
        Map<String, Object> before = new HashMap<>();
        Map<String, Object> after = new HashMap<>();
        for (String field : previousSnapshot.keySet()) {
            if (field.equals("taskId") || field.equals("teamId") || !Objects.equals(previousSnapshot.get(field), currentSnapshot.get(field))) {
                before.put(field, previousSnapshot.get(field));
                after.put(field, currentSnapshot.get(field));
            }
        }
        activityLogs.record(actorId, action, "TASK", taskId, before, after, now);
    }

    private record TeamContext(Team team, Set<UUID> approvedMemberIds) {
    }

    private record LockedTask(Task task, TeamContext teamContext) {
    }

    private void validateSchedule(LocalDateTime startAt, LocalDateTime dueAt) {
        if (startAt.isAfter(dueAt)) throw ApiException.invalidRequest();
    }

    private record TaskUpdateValues(String title, String description, int weight, LocalDateTime startAt, LocalDateTime dueAt,
                                    TaskStatus status, String delayReason, UUID delayReasonAuthorId, LocalDateTime delayReasonUpdatedAt) {
        private static TaskUpdateValues from(Task task, UpdateTaskRequest request, UUID userId, LocalDateTime now) {
            String delayReason = request.getDelayReason() == null ? task.getDelayReason() : request.getDelayReason().strip();
            boolean reasonChanged = !Objects.equals(delayReason, task.getDelayReason());
            return new TaskUpdateValues(
                    request.getTitle() == null ? task.getTitle() : request.getTitle(),
                    request.getDescription() == null ? task.getDescription() : request.getDescription(),
                    request.getEstimatedMinutes() == null ? task.getWeight()
                            : Task.calculateWeightFromEstimatedMinutes(request.getEstimatedMinutes()),
                    request.getStartAt() == null ? task.getStartAt() : request.getStartAt(),
                    request.getDueAt() == null ? task.getDueAt() : request.getDueAt(),
                    request.getStatus() == null ? task.getStatus() : request.getStatus(), delayReason,
                    reasonChanged ? userId : task.getDelayReasonAuthorId(), reasonChanged ? now : task.getDelayReasonUpdatedAt());
        }

        private boolean hasChangesFrom(Task task) {
            return !title.equals(task.getTitle()) || !description.equals(task.getDescription())
                    || weight != task.getWeight() || !sameTime(startAt, task.getStartAt()) || !sameTime(dueAt, task.getDueAt())
                    || status != task.getStatus() || !Objects.equals(delayReason, task.getDelayReason());
        }

        private boolean sameTime(LocalDateTime first, LocalDateTime second) {
            return first.equals(second);
        }
    }
}
