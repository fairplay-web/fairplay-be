package com.fairplay.task.service;

import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.dto.response.TaskAssigneeResponse;
import com.fairplay.task.dto.response.TaskDetailResponse;
import com.fairplay.task.dto.response.TaskDetailResponse.DelayReason;
import com.fairplay.task.dto.response.TaskDetailResponse.DeliverableSummary;
import com.fairplay.task.dto.response.TaskDetailResponse.TaskContribution;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TaskQueryService {
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final DeliverableRepository deliverableRepository;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final UserRepository userRepository;
    private final MembershipAccess membershipAccess;
    private final TaskPolicy taskPolicy;
    private final EvaluationWorkGuard evaluationWorkGuard;

    public List<TaskResponse> getTasks(UUID userId, Long teamId) {
        TeamReadContext teamContext = loadTeamContext(teamId);
        membershipAccess.requireTeamReadAccess(teamContext.team(), userId);
        List<Task> boardTasks = taskRepository.findByTeamIdOrderByCreatedAtDescIdDesc(teamId);
        if (boardTasks.isEmpty()) return List.of();
        List<Long> taskIds = boardTasks.stream().map(Task::getId).toList();
        Map<Long, List<TaskAssignment>> assignmentsByTaskId = taskAssignmentRepository.findByTaskIdInOrderByIdAsc(taskIds).stream()
                .collect(Collectors.groupingBy(TaskAssignment::getTaskId));
        boolean isWorkClosed = evaluationWorkGuard.isWorkClosed(teamId);
        Set<Long> taskIdsWithDeliverables = isWorkClosed ? Set.of()
                : Set.copyOf(deliverableRepository.findTaskIdsWithDeliverables(taskIds));
        return boardTasks.stream().map(task -> buildTaskResponse(task,
                assignmentsByTaskId.getOrDefault(task.getId(), List.of()), userId, teamContext.approvedMemberCount(),
                isWorkClosed, taskIdsWithDeliverables.contains(task.getId()))).toList();
    }

    public TaskDetailResponse getTask(UUID userId, Long taskId) {
        Task task = taskRepository.findById(taskId).orElseThrow(TaskException::notFound);
        TeamReadContext teamContext = loadTeamContext(task.getTeamId());
        membershipAccess.requireTeamReadAccess(teamContext.team(), userId);
        List<TaskAssignment> assignments = taskAssignmentRepository.findByTaskIdOrderByIdAsc(taskId);
        boolean isWorkClosed = evaluationWorkGuard.isWorkClosed(task.getTeamId());
        List<DeliverableSummary> deliverables = deliverableRepository.findByTaskIdOrderByIdAsc(taskId).stream()
                .map(DeliverableSummary::from).toList();
        return new TaskDetailResponse(buildTaskResponse(task, assignments, userId, teamContext.approvedMemberCount(),
                isWorkClosed, !deliverables.isEmpty()), deliverables,
                assignments.stream().sorted(Comparator.comparing(assignment -> assignment.getUserId().toString()))
                        .map(TaskContribution::from).toList(), buildDelayReasonResponse(task));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<TaskAssigneeResponse> recommendAssignees(UUID userId, Long teamId, int count) {
        TeamReadContext teamContext = loadTeamContext(teamId);
        taskPolicy.requireTaskCreationAllowed(userId, teamId, teamContext.approvedMemberCount());
        if (count < 1 || count > 100 || count > teamContext.approvedMemberCount()) throw ApiException.invalidRequest();
        List<UUID> selectedMemberIds = taskRepository.findLeastAssignedMemberIds(teamId, count);
        List<TaskAssigneeResponse> recommendations = new ArrayList<>();
        for (int index = 0; index < selectedMemberIds.size(); index++) {
            int allocationPercent = 100 / count + (index < 100 % count ? 1 : 0);
            recommendations.add(new TaskAssigneeResponse(selectedMemberIds.get(index), allocationPercent));
        }
        return recommendations;
    }

    private TeamReadContext loadTeamContext(Long teamId) {
        Team team = teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
        int approvedMemberCount = teamMembershipRepository.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED)
                .stream().map(TeamMembership::getUserId).collect(Collectors.toSet()).size();
        return new TeamReadContext(team, approvedMemberCount);
    }

    private TaskResponse buildTaskResponse(Task task, List<TaskAssignment> assignments, UUID userId, int approvedMemberCount,
                                           boolean isWorkClosed, boolean hasLinkedDeliverable) {
        CompletionBlockReason reason = taskPolicy.findCompletionBlockReason(task, assignments, userId, approvedMemberCount,
                isWorkClosed, hasLinkedDeliverable);
        return TaskResponse.from(task, assignments.stream().map(TaskAssigneeResponse::from).toList(), reason);
    }

    private DelayReason buildDelayReasonResponse(Task task) {
        if (task.getDelayReason() == null) return null;
        String authorName = task.getDelayReasonAuthorId() == null ? null : userRepository.findById(task.getDelayReasonAuthorId())
                .map(User::getName).orElse(null);
        return new DelayReason(task.getDelayReason(), task.getDelayReasonAuthorId(), authorName, task.getDelayReasonUpdatedAt());
    }

    private record TeamReadContext(Team team, int approvedMemberCount) {}
}
