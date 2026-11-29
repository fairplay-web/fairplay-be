package com.fairplay.task.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.exception.TaskException;
import com.fairplay.team.service.TeamLifecycleGuard;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

@Component
@RequiredArgsConstructor
public class TaskPolicy {
    private final DeliverableRepository deliverableRepository;
    private final EvaluationWorkGuard evaluationWorkGuard;
    private final MembershipAccess membershipAccess;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final Clock clock;

    public void requireTaskCreationAllowed(UUID userId, Long teamId, long approvedMemberCount) {
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        evaluationWorkGuard.requireWorkOpen(teamId);
        teamLifecycleGuard.requireWorkUnlocked(teamId);
        if (approvedMemberCount < 2) throw TaskException.insufficientTeamMembers();
    }

    CompletionBlockReason findCompletionBlockReason(Task task, List<TaskAssignment> assignments,
                                                    UUID userId, long approvedMemberCount) {
        return findCompletionBlockReason(task, assignments, userId, approvedMemberCount,
                () -> evaluationWorkGuard.isWorkClosed(task.getTeamId()),
                () -> deliverableRepository.existsByTaskId(task.getId()));
    }

    CompletionBlockReason findCompletionBlockReason(Task task, List<TaskAssignment> assignments,
                                                    UUID userId, long approvedMemberCount,
                                                    boolean isWorkClosed, boolean hasLinkedDeliverable) {
        return findCompletionBlockReason(task, assignments, userId, approvedMemberCount,
                () -> isWorkClosed, () -> hasLinkedDeliverable);
    }

    private CompletionBlockReason findCompletionBlockReason(Task task, List<TaskAssignment> assignments,
                                                            UUID userId, long approvedMemberCount,
                                                            BooleanSupplier isWorkClosed, BooleanSupplier hasLinkedDeliverable) {
        if (assignments.stream().noneMatch(assignment -> assignment.getUserId().equals(userId))) {
            return CompletionBlockReason.NOT_ASSIGNEE;
        }
        if (isWorkClosed.getAsBoolean()) return CompletionBlockReason.WORK_PERIOD_CLOSED;
        if (!task.getStatus().canComplete()) return CompletionBlockReason.INVALID_TASK_STATE;
        if (approvedMemberCount < 2) return CompletionBlockReason.INSUFFICIENT_TEAM_MEMBERS;
        if (hasMissingContribution(assignments)) return CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED;
        if (!hasLinkedDeliverable.getAsBoolean()) return CompletionBlockReason.DELIVERABLE_REQUIRED;
        if (requiresDelayReason(task, task.getDelayReason(), LocalDateTime.now(clock))) {
            return CompletionBlockReason.DELAY_REASON_REQUIRED;
        }
        return null;
    }

    void requireReadyToComplete(Task task, List<TaskAssignment> assignments,
                                String proposedDelayReason, LocalDateTime changedAt) {
        if (hasMissingContribution(assignments)) throw TaskException.contributionRequired();
        if (!deliverableRepository.existsByTaskId(task.getId())) throw TaskException.deliverableRequired();
        if (requiresDelayReason(task, proposedDelayReason, changedAt)) throw TaskException.delayReasonRequired();
    }

    private boolean hasMissingContribution(List<TaskAssignment> assignments) {
        return assignments.stream().anyMatch(assignment -> assignment.getContributionDescription() == null);
    }

    private boolean requiresDelayReason(Task task, String delayReason, LocalDateTime asOf) {
        return task.getDueAt().isBefore(asOf) && delayReason == null;
    }

    void requireMatchingVersion(Task task, Long expectedVersion) {
        if (!task.getVersion().equals(expectedVersion)) throw TaskException.versionConflict();
    }

    void requireMutableTask(Task task) {
        if (!task.getStatus().isEditable()) throw TaskException.locked();
    }

    void requireValidAssignees(Set<UUID> approvedMemberIds, List<TaskAssigneeRequest> requested) {
        Set<UUID> uniqueAssigneeIds = new HashSet<>();
        int totalAllocationPercent = 0;
        for (TaskAssigneeRequest assignee : requested) {
            if (!uniqueAssigneeIds.add(assignee.userId()) || assignee.allocationPercent() < 1 || assignee.allocationPercent() > 100
                    || !approvedMemberIds.contains(assignee.userId())) throw TaskException.invalidAssignees();
            totalAllocationPercent += assignee.allocationPercent();
        }
        if (totalAllocationPercent != 100) throw TaskException.invalidAssignees();
    }

    void requireValidSchedule(LocalDateTime startAt, LocalDateTime dueAt) {
        if (startAt.isAfter(dueAt)) throw ApiException.invalidRequest();
    }
}
