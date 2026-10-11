package com.fairplay.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.client.EvaluationInput;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.exception.AiEvaluationException;
import com.fairplay.ai.repository.AiEvaluationRepository;
import com.fairplay.outbox.repository.AiEvaluationOutboxRepository;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AiEvaluationExecutionService {
    private final AiEvaluationRepository evaluationRepository;
    private final AiEvaluationOutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final EvaluationInputService evaluationInputService;
    private final TaskRepository taskRepository;
    private final AiEvaluationProperties properties;
    private final Clock clock;
    private final TeamLifecycleGuard teamLifecycleGuard;

    public record Execution(Long outboxId, Long evaluationId, Long taskId, UUID token, int attempt,
                            EvaluationInputService.Policy policy) {}

    @Transactional
    public Execution claim() {
        Long outboxId = outboxRepository.findNextCandidateEventId(OffsetDateTime.now(clock)).orElse(null);
        if (outboxId == null) return null;
        if (!lockTeamForOutbox(outboxId)) return null;
        if (outboxRepository.findReadyEventIdForUpdate(outboxId, OffsetDateTime.now(clock)).isEmpty()) return null;
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID token = UUID.randomUUID();
        outboxRepository.markProcessing(outboxId, token, now.plus(properties.leaseDuration()), now);
        var claimedEvaluation = outboxRepository.findClaimedEvaluation(outboxId, token).orElse(null);
        if (claimedEvaluation == null) {
            outboxRepository.markFinished(outboxId, now);
            return null;
        }
        Execution execution = new Execution(outboxId, claimedEvaluation.getEvaluationId(), claimedEvaluation.getTaskId(),
                token, claimedEvaluation.getAttempts(),
                new EvaluationInputService.Policy(claimedEvaluation.getModel(),
                    EvaluationInputService.extensions(claimedEvaluation.getSupportedExtensions()), claimedEvaluation.getMaxInputBytes()));
        evaluationRepository.markProcessing(execution.evaluationId(), now);
        return execution;
    }

    @Transactional(readOnly = true)
    public EvaluationInput loadInput(Execution execution) {
        var task = taskRepository.findById(execution.taskId()).orElseThrow(() -> new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE));
        if (task.getStatus() != TaskStatus.DONE) throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE);
        return evaluationInputService.load(task, execution.policy());
    }

    @Transactional
    public boolean complete(Execution execution, EvaluationResultValidator.ValidatedResult result) {
        OffsetDateTime now = lockAndValidateExecution(execution);
        if (now == null) return false;
        evaluationRepository.saveResult(execution.evaluationId(), result.status().name(), result.score(), serializeResult(result),
                result.failureCode() == null ? null : result.failureCode().name(), now);
        outboxRepository.markFinished(execution.outboxId(), now);
        return true;
    }

    @Transactional
    public boolean fail(Execution execution, EvaluationFailure failure) {
        OffsetDateTime now = lockAndValidateExecution(execution);
        if (now == null) return false;
        retryOrFinish(execution.outboxId(), execution.evaluationId(), execution.attempt(), failure, now);
        return true;
    }

    @Transactional
    public void recoverExpired() {
        for (Long outboxId : outboxRepository.findLeaseExpiredEventIds(OffsetDateTime.now(clock))) {
            if (!lockTeamForOutbox(outboxId)
                    || outboxRepository.findLeaseExpiredEventIdForUpdate(outboxId, OffsetDateTime.now(clock)).isEmpty()) continue;
            OffsetDateTime now = OffsetDateTime.now(clock);
            var executionState = outboxRepository.findExecutionState(outboxId);
            Long evaluationId = evaluationRepository.findIdByApprovalId(executionState.getApprovalId())
                    .orElseThrow(AiEvaluationException::notFound);
            retryOrFinish(outboxId, evaluationId, executionState.getAttempts(), new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE), now);
        }
    }

    private OffsetDateTime lockAndValidateExecution(Execution execution) {
        if (!lockTeamForOutbox(execution.outboxId())) return null;
        var activeEvent = outboxRepository.findProcessingEventForUpdate(execution.outboxId(), execution.token()).orElse(null);
        OffsetDateTime now = OffsetDateTime.now(clock);
        return activeEvent != null && activeEvent.getLeaseUntil().isAfter(now) ? now : null;
    }

    private boolean lockTeamForOutbox(Long outboxId) {
        Long teamId = outboxRepository.findTeamIdByEventId(outboxId).orElse(null);
        if (teamId == null) return false;
        // Match lifecycle writes: team gate first, then outbox/result rows. Never hold it across the external call.
        teamLifecycleGuard.work(teamId);
        return true;
    }

    private void retryOrFinish(Long outboxId, Long evaluationId, int attempt, EvaluationFailure failure, OffsetDateTime now) {
        if (failure.retryable() && attempt < 3) {
            evaluationRepository.markPendingForRetry(evaluationId, now);
            outboxRepository.scheduleAutomaticRetry(outboxId, now.plusMinutes(attempt == 1 ? 1 : 5), now);
            return;
        }
        evaluationRepository.markNeedsReview(evaluationId, failure.code().name(), now);
        outboxRepository.markFinished(outboxId, now);
    }

    private String serializeResult(EvaluationResultValidator.ValidatedResult result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (Exception serializationFailure) {
            throw new IllegalStateException("평가 데이터 직렬화 실패", serializationFailure);
        }
    }
}
