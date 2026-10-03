package com.fairplay.task.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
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
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Collection;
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
    private final SpaceRepository spaces;
    private final ActivityLogService activityLogs;
    private final Clock clock;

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
        return new TaskDetailResponse(response(task, taskAssignments(taskId), userId, teamContext(task.getTeamId())),
                List.of(), null);
    }

    public TaskResponse createTask(UUID userId, Long teamId, CreateTaskRequest request) {
        lockSpaceForTeam(teamId);
        TeamContext context = teamContext(teamId);
        access.requireApprovedTeamMember(teamId, userId);
        if (context.approved().size() < 2) throw TaskException.insufficientTeamMembers();
        validateWeight(request.weight());
        validateAssignees(context, request.assignees());
        Task task = tasks.save(new Task(teamId, request.title(), request.description(), request.weight(),
                request.dueAt(), OffsetDateTime.now(clock)));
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
        UUID reviewer = task.getCompletionReviewerId();
        if (!eligible(reviewer, context, proposedIds)) reviewer = null;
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
        access.requireTeamLeader(context.team(), userId);
        requireVersion(task, expectedVersion);
        requireMutable(task);
        List<TaskAssignment> current = taskAssignments(taskId);
        Set<UUID> assigned = assigneeIds(current);
        if (defaultReviewer(context, assigned) != null) throw TaskException.defaultReviewerAvailable();
        if (context.approved().stream().allMatch(assigned::contains)) throw TaskException.reviewerUnavailable();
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
        // 현재 작업·배분만 존재한다. 산출물 제거·완료 이력 검사는 각 도메인 구현 시 연결한다.
        tasks.delete(task);
        tasks.flush();
    }

    private LockedTask lockTask(Long taskId) {
        Long teamId = tasks.findTeamIdById(taskId).orElseThrow(TaskException::notFound);
        // 팀 역할 변경과 같은 스페이스 잠금을 먼저 획득하고 작업을 잠근다.
        lockSpaceForTeam(teamId);
        TeamContext context = teamContext(teamId);
        Task task = tasks.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        return new LockedTask(task, context);
    }

    private void lockSpaceForTeam(Long teamId) {
        Long spaceId = teams.findSpaceIdById(teamId).orElseThrow(TeamException::teamNotFound);
        spaces.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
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
        else if (resolveReviewer(task, context, assigned) == null) reason = CompletionBlockReason.REVIEWER_UNAVAILABLE;
        return TaskResponse.from(task, current.stream().map(TaskAssigneeResponse::from).toList(), reason);
    }

    private UUID resolveReviewer(Task task, TeamContext context, Set<UUID> assigned) {
        UUID defaultId = defaultReviewer(context, assigned);
        if (defaultId != null) return defaultId;
        return eligible(task.getCompletionReviewerId(), context, assigned) ? task.getCompletionReviewerId() : null;
    }

    private UUID defaultReviewer(TeamContext context, Set<UUID> assigned) {
        if (eligible(context.team().getLeaderId(), context, assigned)) return context.team().getLeaderId();
        if (eligible(context.team().getDeputyId(), context, assigned)) return context.team().getDeputyId();
        return null;
    }

    private boolean eligible(UUID candidate, TeamContext context, Set<UUID> assigned) {
        return candidate != null && context.approved().contains(candidate) && !assigned.contains(candidate);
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
        assignments.deleteByTaskId(taskId);
        assignments.flush();
        return saveAssignments(taskId, requested);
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
