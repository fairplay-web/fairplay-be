package com.fairplay.task.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.ai.repository.TaskAiReviewRepository;
import com.fairplay.approval.repository.TaskApprovalRepository;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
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
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.OffsetDateTime;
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
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TaskService {
    private static final Set<Integer> ALLOWED_WEIGHTS = Set.of(1, 2, 3, 5, 8);

    private final MembershipAccess membershipAccess;
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamRepository teamRepository;
    private final ActivityLogService activityLogs;
    private final Clock clock;
    private final DeliverableRepository deliverableRepository;
    private final DeliverableService deliverableService;
    private final TaskApprovalRepository taskApprovalRepository;
    private final TeamLifecycleGuard lifecycleGuard;
    private final CompletionReviewerPolicy completionReviewerPolicy;
    private final TaskAiReviewRepository aiReviewRepository;
    private final EvaluationWorkGuard evaluationWorkGuard;

    @Transactional(readOnly = true)
    public List<TaskResponse> getTasks(UUID userId, Long teamId) {
        TeamContext teamContext = loadTeamContext(teamId);
        membershipAccess.requireApprovedTeamMember(teamId, userId);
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
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        List<TaskAssignment> current = taskAssignments(taskId);
        return new TaskDetailResponse(buildTaskResponse(task, current, userId, loadTeamContext(task.getTeamId())),
                deliverableRepository.findByTaskIdOrderByIdAsc(taskId).stream().map(DeliverableSummary::from).toList(),
                taskApprovalRepository.findFirstByTaskIdOrderByRequestedAtDescIdDesc(taskId)
                        .map(approval -> approval.getStatus().name()).orElse(null),
                current.stream().sorted(Comparator.comparing(assignment -> assignment.getUserId().toString()))
                        .map(TaskContribution::from).toList());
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
        OffsetDateTime now = OffsetDateTime.now(clock);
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
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        evaluationWorkGuard.requireWorkOpen(teamId);
        lifecycleGuard.requireWorkUnlocked(teamId);
        if (teamContext.approvedMemberIds().size() < 2) throw TaskException.insufficientTeamMembers();
        validateWeight(request.weight());
        validateSchedule(request.startAt(), request.dueAt());
        validateAssignees(teamContext, request.assignees());
        Set<UUID> assigneeUserIds = request.assignees().stream().map(TaskAssigneeRequest::userId).collect(Collectors.toSet());
        if (!isEligibleReviewer(request.completionReviewerId(), teamContext, assigneeUserIds)) throw TaskException.invalidReviewer();
        Task task = taskRepository.save(new Task(teamId, request.title(), request.description(), request.weight(),
                request.startAt(), request.dueAt(), OffsetDateTime.now(clock), request.completionReviewerId()));
        List<TaskAssignment> saved = saveAssignments(task.getId(), request.assignees());
        return buildTaskResponse(task, saved, userId, teamContext);
    }

    public TaskResponse updateTask(UUID userId, Long taskId, UpdateTaskRequest request) {
        LockedTask locked = lockTask(taskId);
        Task task = locked.task();
        TeamContext teamContext = locked.teamContext();
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        evaluationWorkGuard.requireWorkOpen(task.getTeamId());
        List<TaskAssignment> previous = taskAssignments(taskId);
        requireTaskUpdatePermission(userId, teamContext.team(), request, previous);
        validateTaskUpdate(task, teamContext, request);

        Map<String, Object> before = taskSnapshot(task, previous);
        TaskUpdateValues proposedValues = TaskUpdateValues.from(task, request);
        validateSchedule(proposedValues.startAt(), proposedValues.dueAt());
        Set<UUID> proposedAssigneeIds = request.getAssignees() == null ? assigneeIds(previous)
                : request.getAssignees().stream().map(TaskAssigneeRequest::userId).collect(Collectors.toSet());
        if (!isEligibleReviewer(proposedValues.completionReviewerId(), teamContext, proposedAssigneeIds)) {
            throw TaskException.invalidReviewer();
        }
        Map<UUID, Integer> proposedAllocationByUserId = request.getAssignees() == null ? allocationByUserId(previous)
                : request.getAssignees().stream().collect(Collectors.toMap(
                        TaskAssigneeRequest::userId, TaskAssigneeRequest::allocationPercent));
        boolean hasActualChanges = proposedValues.hasChangesFrom(task) || !proposedAllocationByUserId.equals(allocationByUserId(previous));
        boolean hasReviewInputChanges = !Objects.equals(task.getTitle(), proposedValues.title())
                || !Objects.equals(task.getDescription(), proposedValues.description());
        OffsetDateTime now = OffsetDateTime.now(clock);
        persistTaskUpdate(task, request.getExpectedVersion(), proposedValues, hasActualChanges, now);
        List<TaskAssignment> current = request.getAssignees() == null ? previous : replaceAssignments(taskId, request.getAssignees());
        if (hasReviewInputChanges) aiReviewRepository.invalidateCurrentInput(taskId, now);
        Task updated = getExistingTask(taskId);
        recordChanges(userId, "TASK_UPDATED", taskId, before, taskSnapshot(updated, current), now);
        return buildTaskResponse(updated, current, userId, teamContext);
    }

    private void requireTaskUpdatePermission(UUID userId, Team team, UpdateTaskRequest request,
                                             List<TaskAssignment> previousAssignments) {
        boolean isCurrentAssignee = assigneeIds(previousAssignments).contains(userId);
        if (request.changesDetails() && !isCurrentAssignee) requireTeamEditor(team, userId);
        if (request.getStatus() != null && !isCurrentAssignee) throw ApiException.forbidden();
    }

    private void validateTaskUpdate(Task task, TeamContext teamContext, UpdateTaskRequest request) {
        requireVersion(task, request.getExpectedVersion());
        requireMutable(task);
        if (request.hasNoChanges()) throw TaskException.noChanges();
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (teamContext.approvedMemberIds().size() < 2) throw TaskException.insufficientTeamMembers();
        if (request.getWeight() != null) validateWeight(request.getWeight());
        if (request.getStatus() != null && request.getStatus() != TaskStatus.TODO && request.getStatus() != TaskStatus.IN_PROGRESS) {
            throw TaskException.invalidStatus();
        }
        if (request.getAssignees() != null) validateAssignees(teamContext, request.getAssignees());
    }

    private void persistTaskUpdate(Task task, Long expectedVersion, TaskUpdateValues proposedValues,
                                   boolean hasActualChanges, OffsetDateTime now) {
        if (taskRepository.updateTask(task.getId(), proposedValues.title(), proposedValues.description(), proposedValues.weight(),
                proposedValues.startAt(), proposedValues.dueAt(), proposedValues.status().name(), proposedValues.completionReviewerId(), now,
                hasActualChanges ? now : task.getLastActivityAt(), expectedVersion) != 1) {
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
        if (taskApprovalRepository.existsByTaskId(taskId)) throw TaskException.historyExists();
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
        if (task.getStatus() != TaskStatus.IN_PROGRESS) return CompletionBlockReason.INVALID_TASK_STATE;
        if (!isEligibleReviewer(task.getCompletionReviewerId(), teamContext, assigneeUserIds)) return CompletionBlockReason.REVIEWER_UNAVAILABLE;
        if (userId.equals(task.getCompletionReviewerId())) return CompletionBlockReason.REVIEWER_IS_REQUESTER;
        if (teamContext.approvedMemberIds().size() < 2) return CompletionBlockReason.INSUFFICIENT_TEAM_MEMBERS;
        if (current.size() >= 2 && current.stream().anyMatch(assignment -> assignment.getContributionDescription() == null)) {
            return CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED;
        }
        if (!deliverableRepository.existsByTaskId(task.getId())) return CompletionBlockReason.DELIVERABLE_REQUIRED;
        return null;
    }

    private boolean isEligibleReviewer(UUID reviewerId, TeamContext teamContext, Set<UUID> assigneeIds) {
        return completionReviewerPolicy.selectionType(reviewerId, teamContext.team(), teamContext.approvedMemberIds(), assigneeIds)
                .isPresent();
    }

    private void requireTeamEditor(Team team, UUID userId) {
        if (!team.getLeaderId().equals(userId) && !userId.equals(team.getDeputyId())) throw ApiException.forbidden();
    }

    private void requireVersion(Task task, Long expectedVersion) {
        if (!task.getVersion().equals(expectedVersion)) throw TaskException.versionConflict();
    }

    private void requireMutable(Task task) {
        if (task.getStatus() != TaskStatus.TODO && task.getStatus() != TaskStatus.IN_PROGRESS) throw TaskException.locked();
    }

    private void validateWeight(int weight) {
        if (!ALLOWED_WEIGHTS.contains(weight)) throw TaskException.invalidWeight();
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
        result.put("dueAt", task.getDueAt());
        result.put("startAt", task.getStartAt());
        result.put("status", task.getStatus());
        result.put("completionReviewerId", task.getCompletionReviewerId());
        result.put("assignees", allocationByUserId(current));
        result.put("updatedAt", task.getUpdatedAt());
        result.put("lastActivityAt", task.getLastActivityAt());
        return result;
    }

    private void recordChanges(UUID actorId, String action, Long taskId, Map<String, Object> previousSnapshot,
                               Map<String, Object> currentSnapshot, OffsetDateTime now) {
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

    private void validateSchedule(OffsetDateTime startAt, OffsetDateTime dueAt) {
        if (startAt != null && startAt.isAfter(dueAt)) throw ApiException.invalidRequest();
    }

    private record TaskUpdateValues(String title, String description, int weight, OffsetDateTime startAt, OffsetDateTime dueAt,
                                    TaskStatus status, UUID completionReviewerId) {
        private static TaskUpdateValues from(Task task, UpdateTaskRequest request) {
            return new TaskUpdateValues(
                    request.getTitle() == null ? task.getTitle() : request.getTitle(),
                    request.getDescription() == null ? task.getDescription() : request.getDescription(),
                    request.getWeight() == null ? task.getWeight() : request.getWeight(),
                    request.getStartAt() == null ? task.getStartAt() : request.getStartAt(),
                    request.getDueAt() == null ? task.getDueAt() : request.getDueAt(),
                    request.getStatus() == null ? task.getStatus() : request.getStatus(),
                    request.getCompletionReviewerId() == null
                            ? task.getCompletionReviewerId() : request.getCompletionReviewerId());
        }

        private boolean hasChangesFrom(Task task) {
            return !title.equals(task.getTitle()) || !description.equals(task.getDescription())
                    || weight != task.getWeight() || !sameInstant(startAt, task.getStartAt()) || !sameInstant(dueAt, task.getDueAt())
                    || status != task.getStatus() || !Objects.equals(completionReviewerId, task.getCompletionReviewerId());
        }

        private boolean sameInstant(OffsetDateTime first, OffsetDateTime second) {
            return Objects.equals(first == null ? null : first.toInstant(), second == null ? null : second.toInstant());
        }
    }
}
