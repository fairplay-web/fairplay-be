package com.fairplay.ai.service;

import com.fairplay.ai.client.EvaluationClient;
import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.client.EvaluationInput;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;

@Component
@Slf4j
public class AiEvaluationWorker {
    private final AiEvaluationExecutionService executionService;
    private final EvaluationResultValidator resultValidator;
    private final AiEvaluationProperties properties;
    private final ObjectProvider<EvaluationClient> evaluationClients;
    private final ThreadPoolTaskExecutor evaluationExecutor;
    public AiEvaluationWorker(AiEvaluationExecutionService executionService, EvaluationResultValidator resultValidator,
            AiEvaluationProperties properties, ObjectProvider<EvaluationClient> evaluationClients,
            @Qualifier("aiEvaluationExecutor") ThreadPoolTaskExecutor evaluationExecutor) {
        this.executionService = executionService;
        this.resultValidator = resultValidator;
        this.properties = properties;
        this.evaluationClients = evaluationClients;
        this.evaluationExecutor = evaluationExecutor;
    }
    @Scheduled(scheduler = "aiEvaluationScheduler", initialDelay = 10000, fixedDelay = 5000)
    public void tick() {
        if (!properties.enabled() || !properties.schedulingEnabled()) return;
        EvaluationClient client = evaluationClients.getIfAvailable();
        if (client == null) return;
        executionService.recoverExpired();
        processOne(client);
    }
    public boolean processOne(EvaluationClient client) {
        if (!properties.enabled() || evaluationExecutor.getActiveCount() > 0) return false;
        var execution = executionService.claim();
        if (execution == null) return false;
        try {
            var input = executionService.loadInput(execution);
            String response = requestEvaluation(client, execution, input);
            executionService.complete(execution, resultValidator.validate(response, input));
        } catch (EvaluationFailure failure) { executionService.fail(execution, failure); }
        catch (RuntimeException failure) {
            logUnexpectedFailure(execution, failure);
            executionService.fail(execution, new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE));
        }
        return true;
    }

    private String requestEvaluation(EvaluationClient client, AiEvaluationExecutionService.Execution execution,
            EvaluationInput input) {
        // There is no transaction spanning this external call.
        var evaluationFuture = evaluationExecutor.submit(() -> client.evaluate(input, execution.policy().model()));
        try {
            return evaluationFuture.get(properties.requestTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            evaluationFuture.cancel(true);
            throw new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE);
        } catch (InterruptedException interrupted) {
            evaluationFuture.cancel(true);
            Thread.currentThread().interrupt();
            throw new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE);
        } catch (ExecutionException executionFailure) {
            if (executionFailure.getCause() instanceof EvaluationFailure classifiedFailure) throw classifiedFailure;
            logUnexpectedFailure(execution, executionFailure.getCause());
            throw new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE);
        }
    }

    private void logUnexpectedFailure(AiEvaluationExecutionService.Execution execution, Throwable failure) {
        log.warn("Unexpected AI evaluation failure: outboxId={}, evaluationId={}, taskId={}, exceptionType={}",
                execution.outboxId(), execution.evaluationId(), execution.taskId(), failure.getClass().getName());
    }
}
