package com.fairplay.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.dto.AiEvaluationResponse;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.dto.AiEvaluationResponse.Status;
import com.fairplay.ai.exception.AiEvaluationException;
import com.fairplay.ai.entity.AiEvaluation;
import com.fairplay.ai.repository.AiEvaluationRepository;
import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.entity.TaskApproval;
import com.fairplay.approval.repository.TaskApprovalRepository;
import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.common.api.ApiException;
import com.fairplay.outbox.repository.AiEvaluationOutboxRepository;
import com.fairplay.outbox.entity.AiEvaluationOutboxEvent;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.entity.Task;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.entity.Team;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AiEvaluationService {
    private final AiEvaluationRepository evaluationRepository;
    private final ObjectMapper objectMapper;
    private final TaskRepository taskRepository;
    private final TeamRepository teamRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final TaskApprovalRepository taskApprovalRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final EvaluationInputService evaluationInputService;
    private final AiEvaluationOutboxRepository outboxRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final ActivityLogService activityLogService;
    private final Clock clock;

    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(Long approvalId, Long taskId, OffsetDateTime now) {
        var task = taskRepository.findById(taskId).orElseThrow(TaskException::notFound);
        var policy = evaluationInputService.policy();
        try { evaluationInputService.metadata(task, policy); }
        catch (EvaluationFailure failure) {
            throw AiEvaluationException.invalidInput(EvaluationInputService.completionBlockReason(failure.code()));
        }
        evaluationRepository.insertPending(taskId, approvalId, policy.model(), policy.extensions(), policy.maxBytes(), now);
    }

    @Transactional(readOnly = true)
    public AiEvaluationResponse get(UUID userId, Long taskId) {
        var task = taskRepository.findById(taskId).orElseThrow(TaskException::notFound);
        var team = teamRepository.findById(task.getTeamId()).orElseThrow(TaskException::notFound);
        var approval = findLatestApprovedRequest(taskId).orElse(null);
        requireEvaluationReadPermission(userId, task, team, approval);
        if (approval == null) throw AiEvaluationException.notFound();
        return buildEvaluationResponse(evaluationRepository.findByApprovalId(approval.getId()).orElseThrow(AiEvaluationException::notFound));
    }

    @Transactional
    public AiEvaluationResponse retry(UUID userId, Long taskId) {
        teamLifecycleGuard.workForTask(taskId);
        var task = taskRepository.findById(taskId).orElseThrow(TaskException::notFound);
        requireManualRetryPermission(userId, task);
        teamLifecycleGuard.requireWorkUnlocked(task.getTeamId());
        var approval = findLatestApprovedRequest(taskId).orElseThrow(AiEvaluationException::notFound);
        var event = outboxRepository.findByApprovalIdForUpdate(approval.getId()).orElse(null);
        var evaluation = evaluationRepository.findByApprovalId(approval.getId()).orElseThrow(AiEvaluationException::notFound);
        validateManualRetry(task, evaluation, event);
        OffsetDateTime now = OffsetDateTime.now(clock);
        requeueManualRetry(evaluation, event, now);
        activityLogService.record(userId, "AI_EVALUATION_RETRY_REQUESTED", "AI_EVALUATION", evaluation.getId(),
                Map.of("status", "NEEDS_REVIEW", "failureCode", evaluation.getFailureCode()),
                Map.of("status", "PENDING", "taskId", taskId, "approvalId", approval.getId()), now);
        return buildEvaluationResponse(evaluationRepository.findById(evaluation.getId()).orElseThrow(AiEvaluationException::notFound));
    }

    private Optional<TaskApproval> findLatestApprovedRequest(Long taskId) {
        return taskApprovalRepository.findByTaskIdOrderByRequestedAtDescIdDesc(taskId).stream()
                .filter(approval -> approval.getStatus() == ApprovalStatus.APPROVED).findFirst();
    }

    private void requireEvaluationReadPermission(UUID userId, Task task, Team team, TaskApproval approval) {
        boolean isManager = spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), userId, SpaceMemberRole.MANAGER);
        boolean isApprovedMember = teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(task.getTeamId(), userId, TeamMembershipStatus.APPROVED);
        boolean isAssignee = taskAssignmentRepository.findByTaskIdOrderByIdAsc(task.getId()).stream()
                .anyMatch(assignment -> assignment.getUserId().equals(userId));
        boolean isReviewer = approval != null && approval.getReviewerId().equals(userId);
        if (!isManager && !(isApprovedMember && (isAssignee || isReviewer))) throw ApiException.forbidden();
    }

    private void requireManualRetryPermission(UUID userId, Task task) {
        boolean isApprovedMember = teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(task.getTeamId(), userId, TeamMembershipStatus.APPROVED);
        boolean isAssignee = taskAssignmentRepository.findByTaskIdOrderByIdAsc(task.getId()).stream()
                .anyMatch(assignment -> assignment.getUserId().equals(userId));
        if (!isApprovedMember || !isAssignee) throw ApiException.forbidden();
    }

    private void validateManualRetry(Task task, AiEvaluation evaluation, AiEvaluationOutboxEvent event) {
        if (task.getStatus() != TaskStatus.DONE) throw AiEvaluationException.notRetryable();
        if (evaluation.getStatus().equals("PENDING") || evaluation.getStatus().equals("PROCESSING")) {
            throw AiEvaluationException.inProgress();
        }
        if (evaluation.getStatus().equals("COMPLETED")) throw AiEvaluationException.alreadyCompleted();
        if (!evaluation.getStatus().equals("NEEDS_REVIEW")
                || !List.of("UPSTREAM_UNAVAILABLE", "OUTPUT_VALIDATION_FAILED").contains(evaluation.getFailureCode())) {
            throw AiEvaluationException.notRetryable();
        }
        if (event == null || !event.getStatus().equals("FINISHED")) {
            throw new IllegalStateException("종료된 평가의 실행 예약이 없습니다.");
        }
    }

    private void requeueManualRetry(AiEvaluation evaluation, AiEvaluationOutboxEvent event, OffsetDateTime now) {
        if (evaluationRepository.resetForManualRetry(evaluation.getId(), now) != 1
                || outboxRepository.requeueForManualRetry(event.getId(), now) != 1) {
            throw new IllegalStateException("평가 재시도 예약 상태가 일치하지 않습니다.");
        }
    }

    private AiEvaluationResponse buildEvaluationResponse(AiEvaluation evaluation) {
        EvaluationResultValidator.ValidatedResult result = readStoredResult(evaluation);
        String failure = evaluation.getFailureCode();
        return new AiEvaluationResponse(evaluation.getId(), evaluation.getTaskId(), evaluation.getApprovalId(),
                Status.valueOf(evaluation.getStatus()), evaluation.getScore(),
                result == null ? List.of() : result.criteria(),
                result == null ? failureMessage(failure) : result.reason(),
                result == null ? List.of() : result.unverified(),
                failure == null ? null : FailureCode.valueOf(failure), evaluation.getModel(),
                evaluation.getCreatedAt(), evaluation.getUpdatedAt());
    }
    private EvaluationResultValidator.ValidatedResult readStoredResult(AiEvaluation evaluation) {
        String serializedResult = evaluation.getResultJson();
        if (serializedResult == null) return null;
        try {
            return objectMapper.readValue(serializedResult, EvaluationResultValidator.ValidatedResult.class);
        } catch (Exception invalidStoredResult) {
            throw new IllegalStateException("평가 저장 형식 오류", invalidStoredResult);
        }
    }

    private static String failureMessage(String failure) {
        if (failure == null) return null;
        return switch (FailureCode.valueOf(failure)) {
            case EVALUATION_INPUT_INSUFFICIENT -> "평가할 자료가 부족합니다.";
            case INPUT_FORMAT_UNSUPPORTED -> "현재 모델에서 원본 형식을 지원하지 않습니다.";
            case DOCUMENT_UNREADABLE -> "원본을 읽을 수 없거나 입력이 변경되었습니다.";
            case INPUT_LIMIT_EXCEEDED -> "평가 입력 한도를 초과했습니다.";
            case UPSTREAM_UNAVAILABLE -> "AI 연동에 실패했습니다. 잠시 후 재시도해주세요.";
            case OUTPUT_VALIDATION_FAILED -> "AI 응답이 평가 계약을 만족하지 못했습니다.";
            case PROVIDER_REQUEST_REJECTED -> "AI 요청이 거절되었습니다. 서비스 운영자가 설정·권한·잔액 또는 요청을 확인해야 합니다.";
        };
    }
    public String json(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (Exception failure) { throw new IllegalStateException("평가 데이터 직렬화 실패", failure); }
    }
}
