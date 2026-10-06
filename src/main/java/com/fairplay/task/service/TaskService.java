package com.fairplay.task.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.ai.service.EvaluationInputService;
import com.fairplay.approval.repository.TaskApprovalRepository;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.response.TaskContributionResponse;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.dto.response.CompletionReviewerResponse;
import com.fairplay.task.dto.response.TaskAssigneeResponse;
import com.fairplay.task.dto.response.TaskDetailResponse;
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

    private final MembershipAccess access;
    private final TaskRepository tasks;
    private final TaskAssignmentRepository assignments;
    private final TeamMembershipRepository memberships;
    private final TeamRepository teams;
    private final ActivityLogService activityLogs;
    private final Clock clock;
    private final DeliverableRepository deliverables;
    private final DeliverableService deliverableService;
    private final TaskApprovalRepository approvals;
    private final TeamLifecycleGuard lifecycleGuard;
    private final EvaluationInputService evaluationInputs;

    @Transactional(readOnly = true)
    public List<TaskResponse> getTasks(UUID userId, Long teamId) {
        TeamContext context = teamContext(teamId);
        access.requireApprovedTeamMember(teamId, userId);
        List<Task> board = tasks.findByTeamIdOrderByCreatedAtDescIdDesc(teamId);
        if (board.isEmpty()) return List.of();
        Map<Long, List<TaskAssignment>> byTask = assignments.findByTaskIdInOrderByIdAsc(
                board.stream().map(Task::getId).toList()).stream()
                .collect(Collectors.groupingBy(TaskAssignment::getTaskId));
        return board.stream().map(task -> response(task, byTask.getOrDefault(task.getId(), List.of()), userId, context))
                .toList();
    }

    @Transactional(readOnly = true)
    public TaskDetailResponse getTask(UUID userId, Long taskId) {
        Task task = getExistingTask(taskId);
        access.requireApprovedTeamMember(task.getTeamId(), userId);
        List<TaskAssignment> current = taskAssignments(taskId);
        return new TaskDetailResponse(response(task, current, userId, teamContext(task.getTeamId())),
                deliverables.findByTaskIdOrderByIdAsc(taskId).stream().map(d -> new TaskDetailResponse.DeliverableSummary(
                        d.getId(), d.getTitle(), d.getCategory().name(), d.getType().name(), d.getVersion())).toList(),
                approvals.findFirstByTaskIdOrderByRequestedAtDescIdDesc(taskId)
                        .map(approval -> approval.getStatus().name()).orElse(null),
                current.stream().sorted(Comparator.comparing(assignment -> assignment.getUserId().toString()))
                        .map(assignment -> new TaskDetailResponse.TaskContribution(assignment.getUserId(),
                                assignment.getContributionDescription(), assignment.getContributionUpdatedAt())).toList());
    }

    public TaskContributionResponse updateContribution(UUID userId, Long taskId, UpdateTaskContributionRequest request) {
        LockedTask locked = lockTask(taskId);
        Task task = locked.task();
        access.requireApprovedTeamMember(task.getTeamId(), userId);
        TaskAssignment assignment = taskAssignments(taskId).stream()
                .filter(current -> current.getUserId().equals(userId)).findFirst().orElseThrow(ApiException::forbidden);
        requireVersion(task, request.getExpectedVersion());
        requireMutable(task);
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (locked.context().approved().size() < 2) throw TaskException.insufficientTeamMembers();
        if (!request.isValidDescription()) throw ApiException.invalidRequest();
        OffsetDateTime now = OffsetDateTime.now(clock);
        boolean hasActualChange = assignment.reviseContribution(request.getContributionDescription(), now);
        if (tasks.updateContributionVersion(taskId, now, hasActualChange ? now : task.getLastActivityAt(),
                request.getExpectedVersion()) != 1) throw TaskException.versionConflict();
        Task updated = getExistingTask(taskId);
        activityLogs.record(userId, "TASK_CONTRIBUTION_UPDATED", "TASK", taskId, Map.of(),
                Map.of("taskId", taskId, "userId", userId, "changedField", "contributionDescription"), now);
        return new TaskContributionResponse(taskId, userId, assignment.getContributionDescription(),
                assignment.getContributionUpdatedAt(), updated.getVersion());
    }

    public TaskResponse createTask(UUID userId, Long teamId, CreateTaskRequest request) {
        lifecycleGuard.work(teamId);
        TeamContext context = teamContext(teamId);
        access.requireApprovedTeamMember(teamId, userId);
        lifecycleGuard.requireWorkUnlocked(teamId);
        if (context.approved().size() < 2) throw TaskException.insufficientTeamMembers();
        validateWeight(request.weight());
        validateAssignees(context, request.assignees());
        Set<UUID> assigned = request.assignees().stream().map(TaskAssigneeRequest::userId).collect(Collectors.toSet());
        if (!eligible(request.completionReviewerId(), context, assigned)) throw TaskException.invalidReviewer();
        Task task = tasks.save(new Task(teamId, request.title(), request.description(), request.weight(),
                request.dueAt(), OffsetDateTime.now(clock), request.completionReviewerId()));
        List<TaskAssignment> saved = saveAssignments(task.getId(), request.assignees());
        return response(task, saved, userId, context);
    }

    public TaskResponse updateTask(UUID userId, Long taskId, UpdateTaskRequest request) {
        LockedTask locked = lockTask(taskId);
        Task task = locked.task();
        TeamContext context = locked.context();
        access.requireApprovedTeamMember(task.getTeamId(), userId);
        List<TaskAssignment> previous = taskAssignments(taskId);
        boolean currentAssignee = assigneeIds(previous).contains(userId);
        if (request.changesDetails() && !currentAssignee) requireTeamEditor(context.team(), userId);
        if (request.getStatus() != null && !currentAssignee) throw ApiException.forbidden();
        requireVersion(task, request.getExpectedVersion());
        requireMutable(task);
        if (request.hasNoChanges()) throw TaskException.noChanges();
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (context.approved().size() < 2) throw TaskException.insufficientTeamMembers();
        if (request.getWeight() != null) validateWeight(request.getWeight());
        if (request.getStatus() != null && request.getStatus() != TaskStatus.TODO && request.getStatus() != TaskStatus.IN_PROGRESS) {
            throw TaskException.invalidStatus();
        }
        if (request.getAssignees() != null) validateAssignees(context, request.getAssignees());

        Map<String, Object> before = snapshot(task, previous);
        String title = request.getTitle() == null ? task.getTitle() : request.getTitle();
        String description = request.getDescription() == null ? task.getDescription() : request.getDescription();
        int weight = request.getWeight() == null ? task.getWeight() : request.getWeight();
        OffsetDateTime dueAt = request.getDueAt() == null ? task.getDueAt() : request.getDueAt();
        TaskStatus status = request.getStatus() == null ? task.getStatus() : request.getStatus();
        Set<UUID> proposedIds = request.getAssignees() == null ? assigneeIds(previous)
                : request.getAssignees().stream().map(TaskAssigneeRequest::userId).collect(Collectors.toSet());
        UUID reviewer = request.getCompletionReviewerId() == null
                ? task.getCompletionReviewerId() : request.getCompletionReviewerId();
        if (!eligible(reviewer, context, proposedIds)) throw TaskException.invalidReviewer();
        Map<UUID, Integer> proposedAllocation = request.getAssignees() == null ? allocation(previous)
                : request.getAssignees().stream().collect(Collectors.toMap(
                        TaskAssigneeRequest::userId, TaskAssigneeRequest::allocationPercent));
        boolean changed = !title.equals(task.getTitle()) || !description.equals(task.getDescription())
                || weight != task.getWeight() || !dueAt.toInstant().equals(task.getDueAt().toInstant())
                || status != task.getStatus() || !proposedAllocation.equals(allocation(previous))
                || !Objects.equals(reviewer, task.getCompletionReviewerId());
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (tasks.updateTask(taskId, title, description, weight, dueAt, status.name(), reviewer, now,
                changed ? now : task.getLastActivityAt(), request.getExpectedVersion()) != 1) {
            throw TaskException.versionConflict();
        }
        List<TaskAssignment> current = request.getAssignees() == null ? previous : replaceAssignments(taskId, request.getAssignees());
        Task updated = getExistingTask(taskId);
        recordChanges(userId, "TASK_UPDATED", taskId, before, snapshot(updated, current), now);
        return response(updated, current, userId, context);
    }

    public CompletionReviewerResponse assignCompletionReviewer(UUID userId, Long taskId, UUID reviewerId, Long expectedVersion) {
        LockedTask locked = lockTask(taskId);
        Task task = locked.task();
        TeamContext context = locked.context();
        access.requireApprovedTeamMember(task.getTeamId(), userId);
        List<TaskAssignment> current = taskAssignments(taskId);
        if (!assigneeIds(current).contains(userId)) requireTeamEditor(context.team(), userId);
        requireVersion(task, expectedVersion);
        requireMutable(task);
        Set<UUID> assigned = assigneeIds(current);
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (context.approved().size() < 2) throw TaskException.insufficientTeamMembers();
        if (!eligible(reviewerId, context, assigned)) throw TaskException.invalidReviewer();
        Map<String, Object> before = snapshot(task, current);
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime lastActivityAt = reviewerId.equals(task.getCompletionReviewerId()) ? task.getLastActivityAt() : now;
        if (tasks.assignCompletionReviewer(taskId, reviewerId, now, lastActivityAt, expectedVersion) != 1) {
            throw TaskException.versionConflict();
        }
        Task updated = getExistingTask(taskId);
        recordChanges(userId, "TASK_COMPLETION_REVIEWER_ASSIGNED", taskId, before, snapshot(updated, current), now);
        return new CompletionReviewerResponse(taskId, updated.getCompletionReviewerId(), updated.getVersion());
    }

    public void deleteTask(UUID userId, Long taskId, Long expectedVersion) {
        LockedTask locked = lockTask(taskId);
        Task task = locked.task();
        access.requireApprovedTeamMember(task.getTeamId(), userId);
        requireTeamEditor(locked.context().team(), userId);
        requireVersion(task, expectedVersion);
        requireMutable(task);
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (approvals.existsByTaskId(taskId)) throw TaskException.historyExists();
        deliverableService.deleteForTask(task);
        tasks.delete(task);
        tasks.flush();
    }

    private LockedTask lockTask(Long taskId) {
        lifecycleGuard.workForTask(taskId);
        Task task = tasks.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        return new LockedTask(task, teamContext(task.getTeamId()));
    }

    private TeamContext teamContext(Long teamId) {
        Team team = teams.findById(teamId).orElseThrow(TeamException::teamNotFound);
        Set<UUID> approved = memberships.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED).stream()
                .map(TeamMembership::getUserId).collect(Collectors.toSet());
        return new TeamContext(team, approved);
    }

    private TaskResponse response(Task task, List<TaskAssignment> current, UUID userId, TeamContext context) {
        Set<UUID> assigned = assigneeIds(current);
        CompletionBlockReason reason = null;
        if (!assigned.contains(userId)) reason = CompletionBlockReason.NOT_ASSIGNEE;
        else if (task.getStatus() != TaskStatus.IN_PROGRESS) reason = CompletionBlockReason.INVALID_TASK_STATE;
        else if (!eligible(task.getCompletionReviewerId(), context, assigned)) reason = CompletionBlockReason.REVIEWER_UNAVAILABLE;
        else if (userId.equals(task.getCompletionReviewerId())) reason = CompletionBlockReason.REVIEWER_IS_REQUESTER;
        else if (context.approved().size() < 2) reason = CompletionBlockReason.INSUFFICIENT_TEAM_MEMBERS;
        else if (current.size() >= 2 && current.stream().anyMatch(assignment -> assignment.getContributionDescription() == null)) {
            reason = CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED;
        }
        if (reason == null) reason = evaluationInputs.completionBlock(task, context.team().getSpaceId());
        return TaskResponse.from(task, current.stream().map(TaskAssigneeResponse::from).toList(), reason);
    }

    private boolean eligible(UUID candidate, TeamContext context, Set<UUID> assigned) {
        if (candidate == null || !context.approved().contains(candidate)) return false;
        if (!context.approved().equals(assigned)) return !assigned.contains(candidate);
        return candidate.equals(context.team().getLeaderId()) || candidate.equals(context.team().getDeputyId());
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

    private void validateAssignees(TeamContext context, List<TaskAssigneeRequest> requested) {
        Set<UUID> unique = new HashSet<>();
        int total = 0;
        for (TaskAssigneeRequest assignee : requested) {
            if (!unique.add(assignee.userId()) || assignee.allocationPercent() < 1 || assignee.allocationPercent() > 100
                    || !context.approved().contains(assignee.userId())) throw TaskException.invalidAssignees();
            total += assignee.allocationPercent();
        }
        if (total != 100) throw TaskException.invalidAssignees();
    }

    private Task getExistingTask(Long taskId) {
        return tasks.findById(taskId).orElseThrow(TaskException::notFound);
    }

    private List<TaskAssignment> taskAssignments(Long taskId) {
        return assignments.findByTaskIdOrderByIdAsc(taskId);
    }

    private Set<UUID> assigneeIds(List<TaskAssignment> current) {
        return current.stream().map(TaskAssignment::getUserId).collect(Collectors.toSet());
    }

    private Map<UUID, Integer> allocation(List<TaskAssignment> current) {
        return current.stream().collect(Collectors.toMap(TaskAssignment::getUserId, TaskAssignment::getAllocationPercent));
    }

    private List<TaskAssignment> replaceAssignments(Long taskId, List<TaskAssigneeRequest> requested) {
        List<TaskAssignment> previous = taskAssignments(taskId);
        Map<UUID, TaskAssignment> byUser = previous.stream().collect(Collectors.toMap(TaskAssignment::getUserId, assignment -> assignment));
        Set<UUID> retainedIds = requested.stream().map(TaskAssigneeRequest::userId).collect(Collectors.toSet());
        assignments.deleteAll(previous.stream().filter(assignment -> !retainedIds.contains(assignment.getUserId())).toList());
        assignments.flush();
        return assignments.saveAll(requested.stream().map(assignee -> {
            TaskAssignment assignment = byUser.get(assignee.userId());
            if (assignment == null) return new TaskAssignment(taskId, assignee.userId(), assignee.allocationPercent());
            assignment.changeAllocation(assignee.allocationPercent());
            return assignment;
        }).toList());
    }

    private List<TaskAssignment> saveAssignments(Long taskId, Collection<TaskAssigneeRequest> requested) {
        return assignments.saveAll(requested.stream()
                .map(assignee -> new TaskAssignment(taskId, assignee.userId(), assignee.allocationPercent())).toList());
    }

    private Map<String, Object> snapshot(Task task, List<TaskAssignment> current) {
        Map<String, Object> result = new HashMap<>();
        result.put("taskId", task.getId());
        result.put("teamId", task.getTeamId());
        result.put("version", task.getVersion());
        result.put("title", task.getTitle());
        result.put("description", task.getDescription());
        result.put("weight", task.getWeight());
        result.put("dueAt", task.getDueAt());
        result.put("status", task.getStatus());
        result.put("completionReviewerId", task.getCompletionReviewerId());
        result.put("assignees", allocation(current));
        result.put("updatedAt", task.getUpdatedAt());
        result.put("lastActivityAt", task.getLastActivityAt());
        return result;
    }

    private void recordChanges(UUID actor, String action, Long taskId, Map<String, Object> old,
                               Map<String, Object> current, OffsetDateTime now) {
        Map<String, Object> before = new HashMap<>();
        Map<String, Object> after = new HashMap<>();
        for (String field : old.keySet()) {
            if (field.equals("taskId") || field.equals("teamId") || !Objects.equals(old.get(field), current.get(field))) {
                before.put(field, old.get(field));
                after.put(field, current.get(field));
            }
        }
        activityLogs.record(actor, action, "TASK", taskId, before, after, now);
    }

    private record TeamContext(Team team, Set<UUID> approved) {
    }

    private record LockedTask(Task task, TeamContext context) {
    }
}
