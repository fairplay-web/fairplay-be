package com.fairplay.ai.service;

import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.client.EvaluationInput;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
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
    private final AiEvaluationService evaluations;
    private final EvaluationInputService inputs;
    private final TaskRepository tasks;
    private final AiEvaluationProperties properties;
    private final Clock clock;
    private final TeamLifecycleGuard lifecycleGuard;

    public record Execution(Long outboxId, Long evaluationId, Long taskId, Long approvalId, UUID token, int attempt,
                            EvaluationInputService.Policy policy) {}

    @Transactional
    public Execution claim() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        Long outboxId = outboxRepository.findReadyId(now).orElse(null);
        if (outboxId == null || !lockTeamForOutbox(outboxId) || !outboxRepository.lockReady(outboxId, now)) return null;
        UUID token = UUID.randomUUID();
        outboxRepository.markProcessing(outboxId, token, now.plus(properties.leaseDuration()), now);
        var claimed = outboxRepository.findClaimedEvaluation(outboxId, token).orElse(null);
        if (claimed == null) {
            outboxRepository.markFinished(outboxId, now);
            return null;
        }
        Execution execution = new Execution(outboxId, claimed.evaluationId(), claimed.taskId(), claimed.approvalId(),
                token, claimed.attempts(), new EvaluationInputService.Policy(claimed.model(),
                    EvaluationInputService.extensions(claimed.supportedExtensions()), claimed.maxInputBytes()));
        evaluationRepository.markProcessing(execution.evaluationId(), now);
        return execution;
    }

    @Transactional(readOnly = true)
    public EvaluationInput loadInput(Execution execution) {
        var task = tasks.findById(execution.taskId()).orElseThrow(() -> new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE));
        if (task.getStatus() != TaskStatus.DONE) throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE);
        return inputs.load(task, execution.policy());
    }

    @Transactional
    public boolean complete(Execution execution, EvaluationResultValidator.ValidatedResult result) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!lockActiveExecution(execution, now)) return false;
        evaluationRepository.saveResult(execution.evaluationId(), result.status().name(), result.score(), evaluations.json(result),
                result.failureCode() == null ? null : result.failureCode().name(), now);
        outboxRepository.markFinished(execution.outboxId(), now);
        return true;
    }

    @Transactional
    public boolean fail(Execution execution, EvaluationFailure failure) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!lockActiveExecution(execution, now)) return false;
        retryOrFinish(execution.outboxId(), execution.evaluationId(), execution.attempt(), failure, now);
        return true;
    }

    @Transactional
    public void recoverExpired() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        for (Long outboxId : outboxRepository.findExpiredIds(now)) {
            if (!lockTeamForOutbox(outboxId) || !outboxRepository.lockExpired(outboxId, now)) continue;
            var state = outboxRepository.findExecutionState(outboxId);
            Long evaluationId = evaluationRepository.findIdByApprovalId(state.approvalId());
            retryOrFinish(outboxId, evaluationId, state.attempts(), new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE), now);
        }
    }

    private boolean lockActiveExecution(Execution execution, OffsetDateTime now) {
        if (!lockTeamForOutbox(execution.outboxId())) return false;
        return outboxRepository.lockActiveExecution(execution.outboxId(), execution.token(), now);
    }

    private boolean lockTeamForOutbox(Long outboxId) {
        Long teamId = outboxRepository.findTeamId(outboxId).orElse(null);
        if (teamId == null) return false;
        // Match lifecycle writes: team gate first, then outbox/result rows. Never hold it across the external call.
        lifecycleGuard.work(teamId);
        return true;
    }

    private void retryOrFinish(Long outboxId, Long evaluationId, int attempt, EvaluationFailure failure, OffsetDateTime now) {
        if (failure.retryable() && attempt < 3) {
            evaluationRepository.markPendingForRetry(evaluationId, now);
            outboxRepository.scheduleRetry(outboxId, now.plusMinutes(attempt == 1 ? 1 : 5), now);
        } else {
            evaluationRepository.markNeedsReview(evaluationId, failure.code().name(), now);
            outboxRepository.markFinished(outboxId, now);
        }
    }
}
