package com.fairplay.approval.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.ai.service.EvaluationInputService;
import com.fairplay.ai.exception.AiEvaluationException;
import com.fairplay.approval.dto.ApprovalResponse;
import com.fairplay.approval.dto.ApproveCompletionResponse;
import com.fairplay.approval.dto.CompletionRequestResponse;
import com.fairplay.approval.dto.RejectCompletionResponse;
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
    private final TaskRepository tasks;
    private final TaskAssignmentRepository assignments;
    private final TaskApprovalRepository approvals;
    private final TeamRepository teams;
    private final TeamMembershipRepository memberships;
    private final MembershipAccess access;
    private final ActivityLogService activityLogs;
    private final AiEvaluationOutboxService outbox;
    private final Clock clock;
    private final TeamLifecycleGuard lifecycleGuard;
    private final EvaluationInputService evaluationInputs;

    public CompletionRequestResponse requestCompletion(UUID requesterId, Long taskId, Long expectedVersion) {
        lifecycleGuard.workForTask(taskId);
        Task task = tasks.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        access.requireApprovedTeamMember(task.getTeamId(), requesterId);
        List<TaskAssignment> current = assignments.findByTaskIdOrderByIdAsc(taskId);
        Set<UUID> assigned = current.stream().map(TaskAssignment::getUserId).collect(Collectors.toSet());
        if (!assigned.contains(requesterId)) throw ApiException.forbidden();
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (!task.getVersion().equals(expectedVersion)) throw TaskException.versionConflict();
        if (task.getStatus() != TaskStatus.IN_PROGRESS
                || approvals.existsByTaskIdAndStatus(taskId, ApprovalStatus.PENDING)) {
            throw ApprovalException.invalidTaskState();
        }
        Team team = teams.findById(task.getTeamId()).orElseThrow(TeamException::teamNotFound);
        Set<UUID> approved = memberships.findByTeamIdAndStatus(task.getTeamId(), TeamMembershipStatus.APPROVED)
                .stream().map(TeamMembership::getUserId).collect(Collectors.toSet());
        if (approved.size() < 2) throw TaskException.insufficientTeamMembers();
        ReviewerSelectionType selectionType = selectReviewerType(task.getCompletionReviewerId(), team, approved, assigned);
        if (requesterId.equals(task.getCompletionReviewerId())) throw ApprovalException.reviewerIsRequester();
        if (current.size() >= 2 && current.stream().anyMatch(assignment -> assignment.getContributionDescription() == null)) {
            throw ApprovalException.contributionRequired();
        }
        var inputBlock = evaluationInputs.completionBlock(task, team.getSpaceId());
        if (inputBlock != null) throw AiEvaluationException.invalidInput(inputBlock);
        OffsetDateTime now = OffsetDateTime.now(clock);
        TaskApproval approval = approvals.saveAndFlush(new TaskApproval(taskId, requesterId,
                task.getCompletionReviewerId(), selectionType, task.getVersion(), now));
        transitionTask(task, TaskStatus.PENDING_APPROVAL, now);
        recordDecision(requesterId, "TASK_COMPLETION_REQUESTED", approval, ApprovalStatus.PENDING, now);
        return CompletionRequestResponse.from(approval);
    }

    public ApproveCompletionResponse approve(UUID reviewerId, Long approvalId) {
        TaskApproval approval = decide(reviewerId, approvalId, ApprovalStatus.APPROVED, null);
        return new ApproveCompletionResponse(approval.getId(), approval.getStatus(), approval.getDecidedAt(), TaskStatus.DONE);
    }

    public RejectCompletionResponse reject(UUID reviewerId, Long approvalId, String reason) {
        if (reason == null || reason.strip().length() < 10 || reason.strip().length() > 500) {
            throw ApiException.invalidRequest();
        }
        TaskApproval approval = decide(reviewerId, approvalId, ApprovalStatus.REJECTED, reason.strip());
        // 반복 반려 응답은 이후 작업 수정/재요청과 관계없이 원래 결정 결과를 반환한다.
        return new RejectCompletionResponse(approval.getId(), approval.getStatus(), approval.getReason(), TaskStatus.IN_PROGRESS);
    }

    @Transactional(readOnly = true)
    public List<ApprovalResponse> getReviewRequests(UUID reviewerId, Long teamId, ApprovalStatus status) {
        teams.findById(teamId).orElseThrow(TeamException::teamNotFound);
        access.requireApprovedTeamMember(teamId, reviewerId);
        return approvals.findReviewRequests(teamId, reviewerId, status).stream().map(ApprovalResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<ApprovalResponse> getHistory(UUID userId, Long taskId) {
        Task task = tasks.findById(taskId).orElseThrow(TaskException::notFound);
        access.requireApprovedTeamMember(task.getTeamId(), userId);
        return approvals.findByTaskIdOrderByRequestedAtDescIdDesc(taskId).stream().map(ApprovalResponse::from).toList();
    }

    private TaskApproval decide(UUID reviewerId, Long approvalId, ApprovalStatus decision, String reason) {
        // 작업을 먼저 잠근 뒤 승인 행을 읽어 같은 작업의 수정/요청/결정을 직렬화한다.
        Long taskId = approvals.findTaskIdById(approvalId).orElseThrow(ApprovalException::notFound);
        lifecycleGuard.workForTask(taskId, ApprovalException::notFound);
        Task task = tasks.findByIdForUpdate(taskId).orElseThrow(ApprovalException::notFound);
        TaskApproval approval = approvals.findById(approvalId).orElseThrow(ApprovalException::notFound);
        access.requireApprovedTeamMember(task.getTeamId(), reviewerId);
        if (!reviewerId.equals(approval.getReviewerId()) || reviewerId.equals(approval.getRequesterId())) {
            throw ApiException.forbidden();
        }
        if (approval.getStatus() == decision) return approval;
        if (approval.getStatus() != ApprovalStatus.PENDING) throw ApprovalException.alreadyDecided();
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (approval.getReviewerSelectionType() == ReviewerSelectionType.NON_ASSIGNEE
                && assignments.findByTaskIdOrderByIdAsc(taskId).stream()
                    .anyMatch(assignment -> reviewerId.equals(assignment.getUserId()))) throw ApiException.forbidden();
        if (task.getStatus() != TaskStatus.PENDING_APPROVAL || task.getVersion() != approval.getTaskVersion() + 1) {
            throw ApprovalException.invalidApprovalState();
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        approval.decide(decision, reason, now);
        approvals.flush();
        transitionTask(task, decision == ApprovalStatus.APPROVED ? TaskStatus.DONE : TaskStatus.IN_PROGRESS, now);
        if (decision == ApprovalStatus.APPROVED) outbox.enqueueApprovedTask(approvalId, taskId, now);
        recordDecision(reviewerId, decision == ApprovalStatus.APPROVED ? "TASK_COMPLETION_APPROVED" : "TASK_COMPLETION_REJECTED",
                approval, decision, now);
        return approval;
    }

    private ReviewerSelectionType selectReviewerType(UUID reviewerId, Team team, Set<UUID> approved, Set<UUID> assigned) {
        if (reviewerId == null || !approved.contains(reviewerId)) throw ApprovalException.reviewerUnavailable();
        if (!assigned.contains(reviewerId)) return ReviewerSelectionType.NON_ASSIGNEE;
        if (approved.equals(assigned)) {
            if (reviewerId.equals(team.getLeaderId())) return ReviewerSelectionType.ALL_ASSIGNED_LEADER;
            if (reviewerId.equals(team.getDeputyId())) return ReviewerSelectionType.ALL_ASSIGNED_DEPUTY;
        }
        throw ApprovalException.reviewerUnavailable();
    }

    private void transitionTask(Task task, TaskStatus status, OffsetDateTime now) {
        if (tasks.transitionApprovalStatus(task.getId(), status.name(), now, task.getVersion()) != 1) {
            throw TaskException.versionConflict();
        }
    }

    private void recordDecision(UUID actorId, String action, TaskApproval approval, ApprovalStatus status, OffsetDateTime now) {
        activityLogs.record(actorId, action, "TASK_APPROVAL", approval.getId(), Map.of(),
                Map.of("taskId", approval.getTaskId(), "approvalId", approval.getId(), "status", status,
                        "requesterId", approval.getRequesterId(), "reviewerId", approval.getReviewerId()), now);
    }
}
