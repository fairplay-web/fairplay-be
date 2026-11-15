package com.fairplay.ai.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.task.entity.Task;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AiReviewPolicy {
    private final MembershipAccess membershipAccess;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final EvaluationWorkGuard evaluationWorkGuard;

    public void requireAssignee(Task task, UUID userId) {
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        if (!isAssignee(task.getId(), userId)) throw ApiException.forbidden();
    }

    public boolean isAssignee(Long taskId, UUID userId) {
        return taskAssignmentRepository.findByTaskIdOrderByIdAsc(taskId).stream().anyMatch(assignment -> assignment.getUserId().equals(userId));
    }

    public void requireExecutable(Task task) {
        evaluationWorkGuard.requireWorkOpen(task.getTeamId());
        if (!task.getStatus().isEditable()) throw TaskException.locked();
        teamLifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (teamMembershipRepository.countByTeamIdAndStatus(task.getTeamId(), TeamMembershipStatus.APPROVED) < 2) {
            throw TaskException.insufficientTeamMembers();
        }
    }
}
