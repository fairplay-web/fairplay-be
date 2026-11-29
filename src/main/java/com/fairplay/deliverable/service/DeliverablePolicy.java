package com.fairplay.deliverable.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.task.entity.Task;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamLifecycleGuard;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@RequiredArgsConstructor
public class DeliverablePolicy {
    private final MembershipAccess membershipAccess;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final EvaluationWorkGuard evaluationWorkGuard;
    private final TeamLifecycleGuard teamLifecycleGuard;

    public void requireCreationAllowed(UUID currentUserId, Long teamId, Task task) {
        membershipAccess.requireApprovedTeamMember(teamId, currentUserId);
        evaluationWorkGuard.requireWorkOpen(teamId);
        if (task != null) {
            requireTaskDeliverableModificationPermission(task, currentUserId);
        }
        teamLifecycleGuard.requireWorkUnlocked(teamId);
    }

    public void requireUpdatePermission(UUID currentUserId, Deliverable deliverable, Task task) {
        membershipAccess.requireApprovedTeamMember(deliverable.getTeamId(), currentUserId);
        if (task != null) {
            requireTaskDeliverableModificationPermission(task, currentUserId);
        }
    }

    public void requireDeletePermission(UUID currentUserId, Deliverable deliverable, Task task) {
        membershipAccess.requireApprovedTeamMember(deliverable.getTeamId(), currentUserId);
        if (task != null) {
            requireTaskAssigneeWithEditableState(task, currentUserId);
        }
    }

    private void requireTaskDeliverableModificationPermission(Task task, UUID currentUserId) {
        requireTaskAssigneeWithEditableState(task, currentUserId);
        if (teamMembershipRepository.countByTeamIdAndStatus(task.getTeamId(), TeamMembershipStatus.APPROVED) < 2) {
            throw TaskException.insufficientTeamMembers();
        }
    }

    private void requireTaskAssigneeWithEditableState(Task task, UUID currentUserId) {
        if (taskAssignmentRepository.findByTaskIdOrderByIdAsc(task.getId()).stream()
                .noneMatch(assignment -> currentUserId.equals(assignment.getUserId()))) {
            throw ApiException.forbidden();
        }
        if (!task.getStatus().isEditable()) {
            throw TaskException.locked();
        }
    }
}
