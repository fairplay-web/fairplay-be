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
import com.fairplay.approval.repository.TaskApprovalRepository;
import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.common.api.ApiException;
import com.fairplay.outbox.repository.AiEvaluationOutboxRepository;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AiEvaluationService {
    private final AiEvaluationRepository evaluations;
    private final ObjectMapper mapper;
    private final TaskRepository tasks;
    private final TeamRepository teams;
    private final TaskAssignmentRepository assignments;
    private final TaskApprovalRepository approvals;
    private final TeamMembershipRepository memberships;
    private final SpaceMembershipRepository spaceMembers;
    private final EvaluationInputService inputs;
    private final AiEvaluationOutboxRepository outbox;
    private final TeamLifecycleGuard lifecycleGuard;
    private final ActivityLogService activityLogs;
    private final Clock clock;

    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(Long approvalId, Long taskId, OffsetDateTime now) {
        var task = tasks.findById(taskId).orElseThrow(TaskException::notFound);
        var policy = inputs.policy();
        try { inputs.metadata(task, policy); }
        catch (EvaluationFailure failure) {
            throw AiEvaluationException.invalidInput(EvaluationInputService.completionBlockReason(failure.code()));
        }
        evaluations.insertPending(taskId, approvalId, policy.model(), policy.extensions(), policy.maxBytes(), now);
    }

    @Transactional(readOnly = true)
    public AiEvaluationResponse get(UUID userId, Long taskId) {
        var task = tasks.findById(taskId).orElseThrow(TaskException::notFound);
        var team = teams.findById(task.getTeamId()).orElseThrow(TaskException::notFound);
        var approval = approvals.findByTaskIdOrderByRequestedAtDescIdDesc(taskId).stream()
                .filter(current -> current.getStatus() == ApprovalStatus.APPROVED).findFirst().orElse(null);
        boolean manager = spaceMembers.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), userId, SpaceMemberRole.MANAGER);
        boolean approved = memberships.existsByTeamIdAndUserIdAndStatus(task.getTeamId(), userId, TeamMembershipStatus.APPROVED);
        boolean assignee = assignments.findByTaskIdOrderByIdAsc(taskId).stream()
                .anyMatch(assignment -> assignment.getUserId().equals(userId));
        boolean reviewer = approval != null && approval.getReviewerId().equals(userId);
        if (!manager && !(approved && (assignee || reviewer))) throw ApiException.forbidden();
        if (approval == null) throw AiEvaluationException.notFound();
        return response(evaluations.findByApprovalId(approval.getId()).orElseThrow(AiEvaluationException::notFound));
    }

    @Transactional
    public AiEvaluationResponse retry(UUID userId, Long taskId) {
        lifecycleGuard.workForTask(taskId);
        var task = tasks.findById(taskId).orElseThrow(TaskException::notFound);
        boolean approvedMember = memberships.existsByTeamIdAndUserIdAndStatus(task.getTeamId(), userId, TeamMembershipStatus.APPROVED);
        boolean assignee = assignments.findByTaskIdOrderByIdAsc(taskId).stream()
                .anyMatch(assignment -> assignment.getUserId().equals(userId));
        if (!approvedMember || !assignee) throw ApiException.forbidden();
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        var approval = approvals.findByTaskIdOrderByRequestedAtDescIdDesc(taskId).stream()
                .filter(current -> current.getStatus() == ApprovalStatus.APPROVED).findFirst()
                .orElseThrow(AiEvaluationException::notFound);
        var event = outbox.findByApprovalIdForUpdate(approval.getId()).orElse(null);
        var evaluation = evaluations.findByApprovalId(approval.getId()).orElseThrow(AiEvaluationException::notFound);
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
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (evaluations.resetForManualRetry(evaluation.getId(), now) != 1
                || outbox.requeueForManualRetry(event.getId(), now) != 1) {
            throw new IllegalStateException("평가 재시도 예약 상태가 일치하지 않습니다.");
        }
        activityLogs.record(userId, "AI_EVALUATION_RETRY_REQUESTED", "AI_EVALUATION", evaluation.getId(),
                Map.of("status", "NEEDS_REVIEW", "failureCode", evaluation.getFailureCode()),
                Map.of("status", "PENDING", "taskId", taskId, "approvalId", approval.getId()), now);
        return response(evaluations.findById(evaluation.getId()).orElseThrow(AiEvaluationException::notFound));
    }

    private AiEvaluationResponse response(AiEvaluation evaluation) {
        EvaluationResultValidator.ValidatedResult result = null;
        String serialized = evaluation.getResultJson();
        if (serialized != null) {
            try { result = mapper.readValue(serialized, EvaluationResultValidator.ValidatedResult.class); }
            catch (Exception invalidStoredResult) { throw new IllegalStateException("평가 저장 형식 오류", invalidStoredResult); }
        }
        String failure = evaluation.getFailureCode();
        return new AiEvaluationResponse(evaluation.getId(), evaluation.getTaskId(), evaluation.getApprovalId(),
                Status.valueOf(evaluation.getStatus()), evaluation.getScore(),
                result == null ? List.of() : result.criteria(),
                result == null ? failureMessage(failure) : result.reason(),
                result == null ? List.of() : result.unverified(),
                failure == null ? null : FailureCode.valueOf(failure), evaluation.getModel(),
                evaluation.getCreatedAt(), evaluation.getUpdatedAt());
    }
    public static String failureMessage(String failure) {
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
        try { return mapper.writeValueAsString(value); }
        catch (Exception failure) { throw new IllegalStateException("평가 데이터 직렬화 실패", failure); }
    }
}
