package com.fairplay.task.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.exception.TaskException;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class TaskPolicy {
    private final DeliverableRepository deliverableRepository;
    private final EvaluationWorkGuard evaluationWorkGuard;
    private final MembershipAccess membershipAccess;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final Clock clock;

    public void requireTaskCreationAllowed(UUID userId, Long teamId, int approvedMemberCount) {
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        evaluationWorkGuard.requireWorkOpen(teamId);
        teamLifecycleGuard.requireWorkUnlocked(teamId);
        if (approvedMemberCount < 2) throw TaskException.insufficientTeamMembers();
    }

    public CompletionBlockReason findCompletionBlockReason(Task task, List<TaskAssignment> assignments,
                                                 UUID userId, int approvedMemberCount) {
        if (assignments.stream().noneMatch(assignment -> assignment.getUserId().equals(userId))) {
            return CompletionBlockReason.NOT_ASSIGNEE;
        }
        if (evaluationWorkGuard.isWorkClosed(task.getTeamId())) return CompletionBlockReason.WORK_PERIOD_CLOSED;
        if (!task.getStatus().canComplete()) return CompletionBlockReason.INVALID_TASK_STATE;
        if (approvedMemberCount < 2) return CompletionBlockReason.INSUFFICIENT_TEAM_MEMBERS;
        CompletionBlockReason missingInput = findMissingRequiredInput(task, assignments);
        if (missingInput != null) return missingInput;
        if (requiresDelayReason(task, task.getDelayReason(), LocalDateTime.now(clock))) {
            return CompletionBlockReason.DELAY_REASON_REQUIRED;
        }
        return null;
    }

    public void requireReadyToComplete(Task task, List<TaskAssignment> assignments,
                                       String proposedDelayReason, LocalDateTime changedAt) {
        if (!task.getStatus().canComplete()) throw ApiException.invalidRequest();
        CompletionBlockReason missingInput = findMissingRequiredInput(task, assignments);
        if (missingInput == CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED) {
            throw TaskException.contributionRequired();
        }
        if (missingInput == CompletionBlockReason.DELIVERABLE_REQUIRED) throw TaskException.deliverableRequired();
        if (requiresDelayReason(task, proposedDelayReason, changedAt)) throw TaskException.delayReasonRequired();
    }

    private CompletionBlockReason findMissingRequiredInput(Task task, List<TaskAssignment> assignments) {
        if (assignments.stream().anyMatch(assignment -> assignment.getContributionDescription() == null)) {
            return CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED;
        }
        if (!deliverableRepository.existsByTaskId(task.getId())) return CompletionBlockReason.DELIVERABLE_REQUIRED;
        return null;
    }

    private boolean requiresDelayReason(Task task, String delayReason, LocalDateTime asOf) {
        return task.getDueAt().isBefore(asOf) && delayReason == null;
    }
}
