package com.fairplay.approval.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.ai.service.EvaluationInputService;
import com.fairplay.ai.exception.AiEvaluationException;
import com.fairplay.approval.dto.ApprovalResponse;
import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.entity.ReviewerSelectionType;
import com.fairplay.approval.entity.TaskApproval;
import com.fairplay.approval.exception.ApprovalException;
import com.fairplay.approval.repository.TaskApprovalRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.outbox.service.AiEvaluationOutboxService;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.task.service.CompletionReviewerPolicy;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class ApprovalService {
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final TaskApprovalRepository taskApprovalRepository;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final MembershipAccess membershipAccess;
    private final ActivityLogService activityLogService;
    private final AiEvaluationOutboxService aiEvaluationOutboxService;
    private final Clock clock;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final EvaluationInputService evaluationInputService;
    private final CompletionReviewerPolicy completionReviewerPolicy;

    public ApprovalResponse requestCompletion(UUID requesterId, Long taskId, Long expectedVersion) {
        teamLifecycleGuard.workForTask(taskId);
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), requesterId);
        List<TaskAssignment> taskAssignments = taskAssignmentRepository.findByTaskIdOrderByIdAsc(taskId);
        Set<UUID> assigneeIds = taskAssignments.stream().map(TaskAssignment::getUserId).collect(Collectors.toSet());
        if (!assigneeIds.contains(requesterId)) throw ApiException.forbidden();
        validateCompletionRequest(task, expectedVersion);
        ReviewerSelectionType selectionType = validateCompletionReviewer(task, assigneeIds);
        if (requesterId.equals(task.getCompletionReviewerId())) throw ApprovalException.reviewerIsRequester();
        validateCompletionMaterials(task, taskAssignments);
        OffsetDateTime now = OffsetDateTime.now(clock);
        TaskApproval approval = taskApprovalRepository.saveAndFlush(new TaskApproval(taskId, requesterId,
                task.getCompletionReviewerId(), selectionType, task.getVersion(), now));
        transitionTaskStatus(task, TaskStatus.PENDING_APPROVAL, now);
        recordApprovalActivity(requesterId, "TASK_COMPLETION_REQUESTED", approval, now);
        return ApprovalResponse.from(approval);
    }

    private void validateCompletionRequest(Task task, Long expectedVersion) {
        teamLifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (!task.getVersion().equals(expectedVersion)) throw TaskException.versionConflict();
        if (task.getStatus() != TaskStatus.IN_PROGRESS
                || taskApprovalRepository.existsByTaskIdAndStatus(task.getId(), ApprovalStatus.PENDING)) {
            throw ApprovalException.invalidTaskState();
        }
    }

    private ReviewerSelectionType validateCompletionReviewer(Task task, Set<UUID> assigneeIds) {
        Team team = teamRepository.findById(task.getTeamId()).orElseThrow(TeamException::teamNotFound);
        Set<UUID> approvedMemberIds = teamMembershipRepository.findByTeamIdAndStatus(task.getTeamId(), TeamMembershipStatus.APPROVED)
                .stream().map(TeamMembership::getUserId).collect(Collectors.toSet());
        if (approvedMemberIds.size() < 2) throw TaskException.insufficientTeamMembers();
        return completionReviewerPolicy
                .selectionType(task.getCompletionReviewerId(), team, approvedMemberIds, assigneeIds)
                .orElseThrow(ApprovalException::reviewerUnavailable);
    }

    private void validateCompletionMaterials(Task task, List<TaskAssignment> taskAssignments) {
        if (taskAssignments.size() >= 2
                && taskAssignments.stream().anyMatch(assignment -> assignment.getContributionDescription() == null)) {
            throw ApprovalException.contributionRequired();
        }
        var completionBlockReason = evaluationInputService.completionBlock(task);
        if (completionBlockReason != null) throw AiEvaluationException.invalidInput(completionBlockReason);
    }

    public ApprovalResponse approve(UUID reviewerId, Long approvalId) {
        LockedApproval locked = lockApproval(approvalId);
        TaskApproval approval = locked.approval();
        requireReviewer(locked.task(), approval, reviewerId);
        if (approval.getStatus() == ApprovalStatus.APPROVED) return ApprovalResponse.from(approval);
        validatePendingDecision(locked.task(), approval, reviewerId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        approval.approve(now);
        taskApprovalRepository.flush();
        transitionTaskStatus(locked.task(), TaskStatus.DONE, now);
        aiEvaluationOutboxService.enqueueApprovedTask(approvalId, approval.getTaskId(), now);
        recordApprovalActivity(reviewerId, "TASK_COMPLETION_APPROVED", approval, now);
        return ApprovalResponse.from(approval);
    }

    public ApprovalResponse reject(UUID reviewerId, Long approvalId, String reason) {
        String rejectionReason = normalizeRejectionReason(reason);
        LockedApproval locked = lockApproval(approvalId);
        TaskApproval approval = locked.approval();
        requireReviewer(locked.task(), approval, reviewerId);
        if (approval.getStatus() == ApprovalStatus.REJECTED) return ApprovalResponse.from(approval);
        validatePendingDecision(locked.task(), approval, reviewerId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        approval.reject(rejectionReason, now);
        taskApprovalRepository.flush();
        transitionTaskStatus(locked.task(), TaskStatus.IN_PROGRESS, now);
        recordApprovalActivity(reviewerId, "TASK_COMPLETION_REJECTED", approval, now);
        return ApprovalResponse.from(approval);
    }

    @Transactional(readOnly = true)
    public List<ApprovalResponse> getReviewRequests(UUID reviewerId, Long teamId, ApprovalStatus status) {
        teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
        membershipAccess.requireApprovedTeamMember(teamId, reviewerId);
        return taskApprovalRepository.findReviewRequests(teamId, reviewerId, status).stream().map(ApprovalResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<ApprovalResponse> getHistory(UUID userId, Long taskId) {
        Task task = taskRepository.findById(taskId).orElseThrow(TaskException::notFound);
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        return taskApprovalRepository.findByTaskIdOrderByRequestedAtDescIdDesc(taskId).stream().map(ApprovalResponse::from).toList();
    }

    private LockedApproval lockApproval(Long approvalId) {
        // 작업을 먼저 잠근 뒤 승인 행을 읽어 같은 작업의 수정/요청/결정을 직렬화한다.
        Long taskId = taskApprovalRepository.findTaskIdById(approvalId).orElseThrow(ApprovalException::notFound);
        teamLifecycleGuard.workForTask(taskId, ApprovalException::notFound);
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(ApprovalException::notFound);
        TaskApproval approval = taskApprovalRepository.findById(approvalId).orElseThrow(ApprovalException::notFound);
        return new LockedApproval(task, approval);
    }

    private void requireReviewer(Task task, TaskApproval approval, UUID reviewerId) {
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), reviewerId);
        if (!reviewerId.equals(approval.getReviewerId()) || reviewerId.equals(approval.getRequesterId())) {
            throw ApiException.forbidden();
        }
    }

    private void validatePendingDecision(Task task, TaskApproval approval, UUID reviewerId) {
        if (approval.getStatus() != ApprovalStatus.PENDING) throw ApprovalException.alreadyDecided();
        teamLifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (approval.getReviewerSelectionType() == ReviewerSelectionType.NON_ASSIGNEE
                && taskAssignmentRepository.findByTaskIdOrderByIdAsc(task.getId()).stream()
                    .anyMatch(assignment -> reviewerId.equals(assignment.getUserId()))) throw ApiException.forbidden();
        if (task.getStatus() != TaskStatus.PENDING_APPROVAL || task.getVersion() != approval.getTaskVersion() + 1) {
            throw ApprovalException.invalidApprovalState();
        }
    }

    private String normalizeRejectionReason(String reason) {
        if (reason == null) throw ApiException.invalidRequest();
        String rejectionReason = reason.strip();
        if (rejectionReason.length() < 10 || rejectionReason.length() > 500) throw ApiException.invalidRequest();
        return rejectionReason;
    }

    private void transitionTaskStatus(Task task, TaskStatus status, OffsetDateTime now) {
        if (taskRepository.transitionApprovalStatus(task.getId(), status.name(), now, task.getVersion()) != 1) {
            throw TaskException.versionConflict();
        }
    }

    private void recordApprovalActivity(UUID actorId, String action, TaskApproval approval, OffsetDateTime now) {
        activityLogService.record(actorId, action, "TASK_APPROVAL", approval.getId(), Map.of(),
                Map.of("taskId", approval.getTaskId(), "approvalId", approval.getId(), "status", approval.getStatus(),
                        "requesterId", approval.getRequesterId(), "reviewerId", approval.getReviewerId()), now);
    }

    private record LockedApproval(Task task, TaskApproval approval) {
    }
}
