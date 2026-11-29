package com.fairplay.task.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.exception.TaskException;
import com.fairplay.team.entity.Team;
import com.fairplay.team.service.TeamLifecycleGuard;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class TaskUpdatePolicy {
    private final TaskPolicy taskPolicy;
    private final TeamLifecycleGuard teamLifecycleGuard;

    TaskUpdateValues prepareUpdate(UUID userId, Team team, Set<UUID> approvedMemberIds, Task task,
                                   List<TaskAssignment> previousAssignments, UpdateTaskRequest request, LocalDateTime now) {
        boolean revisingWithDepartedAssignees = task.getStatus() == TaskStatus.DONE
                && request.getStatus() == TaskStatus.REVISING
                && previousAssignments.stream()
                        .anyMatch(assignment -> !approvedMemberIds.contains(assignment.getUserId()));
        requireTaskUpdatePermission(userId, team, request, previousAssignments, revisingWithDepartedAssignees);
        validateTaskUpdate(task, approvedMemberIds, request, revisingWithDepartedAssignees);
        validateScheduleUpdate(task, request);
        validateDelayReasonUpdate(task, request, now);
        TaskUpdateValues proposedValues = TaskUpdateValues.from(task, request, userId, now);
        taskPolicy.requireValidSchedule(proposedValues.startAt(), proposedValues.dueAt());
        return proposedValues;
    }

    private void requireTaskUpdatePermission(UUID userId, Team team, UpdateTaskRequest request,
                                             List<TaskAssignment> previousAssignments,
                                             boolean revisingWithDepartedAssignees) {
        boolean isCurrentAssignee = previousAssignments.stream().anyMatch(assignment -> assignment.getUserId().equals(userId));
        if (request.getDelayReason() != null && !isCurrentAssignee) {
            throw ApiException.forbidden();
        }
        if (request.changesDetails() && !isCurrentAssignee && !team.getLeaderId().equals(userId)) {
            throw ApiException.forbidden();
        }
        boolean canReviseAsLeader = revisingWithDepartedAssignees && team.getLeaderId().equals(userId);
        if (request.getStatus() != null && !isCurrentAssignee && !canReviseAsLeader) {
            throw ApiException.forbidden();
        }
    }

    private void validateTaskUpdate(Task task, Set<UUID> approvedMemberIds, UpdateTaskRequest request,
                                    boolean revisingWithDepartedAssignees) {
        taskPolicy.requireMatchingVersion(task, request.getExpectedVersion());
        if (request.hasNoChanges()) throw TaskException.noChanges();
        teamLifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (approvedMemberIds.size() < 2) throw TaskException.insufficientTeamMembers();
        validateStatusChange(task, request, revisingWithDepartedAssignees);
        if (request.getAssignees() != null) taskPolicy.requireValidAssignees(approvedMemberIds, request.getAssignees());
    }

    private void validateStatusChange(Task task, UpdateTaskRequest request, boolean revisingWithDepartedAssignees) {
        TaskStatus target = request.getStatus();
        if (target == null) {
            taskPolicy.requireMutableTask(task);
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

    record TaskUpdateValues(String title, String description, int weight, LocalDateTime startAt, LocalDateTime dueAt,
                                    TaskStatus status, String delayReason, UUID delayReasonAuthorId, LocalDateTime delayReasonUpdatedAt) {
        static TaskUpdateValues from(Task task, UpdateTaskRequest request, UUID userId, LocalDateTime now) {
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

        boolean hasChangesFrom(Task task) {
            return !title.equals(task.getTitle()) || !description.equals(task.getDescription())
                    || weight != task.getWeight() || !startAt.equals(task.getStartAt()) || !dueAt.equals(task.getDueAt())
                    || status != task.getStatus() || !Objects.equals(delayReason, task.getDelayReason());
        }
    }
}
