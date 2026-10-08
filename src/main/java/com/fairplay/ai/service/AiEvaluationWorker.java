package com.fairplay.ai.service;

import com.fairplay.ai.client.EvaluationClient;
import com.fairplay.ai.client.EvaluationFailure;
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
    private final AiEvaluationExecutionService executions;
    private final EvaluationResultValidator validator;
    private final AiEvaluationProperties properties;
    private final ObjectProvider<EvaluationClient> clients;
    private final ThreadPoolTaskExecutor executor;
    public AiEvaluationWorker(AiEvaluationExecutionService executions, EvaluationResultValidator validator,
            AiEvaluationProperties properties, ObjectProvider<EvaluationClient> clients,
            @Qualifier("aiEvaluationExecutor") ThreadPoolTaskExecutor executor) {
        this.executions = executions; this.validator = validator; this.properties = properties; this.clients = clients;
        this.executor = executor;
    }
    @Scheduled(scheduler = "aiEvaluationScheduler", initialDelay = 10000, fixedDelay = 5000)
    public void tick() {
        if (!properties.enabled() || !properties.schedulingEnabled()) return;
        EvaluationClient client = clients.getIfAvailable();
        if (client == null) return;
        executions.recoverExpired();
        processOne(client);
    }
    public boolean processOne(EvaluationClient client) {
        if (!properties.enabled() || executor.getActiveCount() > 0) return false;
        var execution = executions.claim();
        if (execution == null) return false;
        try {
            var input = executions.loadInput(execution);
            // There is no transaction spanning this external call.
            var future = executor.submit(() -> client.evaluate(input, execution.policy().model()));
            String response;
            try { response = future.get(properties.requestTimeout().toMillis(), TimeUnit.MILLISECONDS); }
            catch (TimeoutException failure) {
                future.cancel(true);
                throw new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE);
            } catch (InterruptedException failure) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE);
            } catch (ExecutionException failure) {
                if (failure.getCause() instanceof EvaluationFailure classified) throw classified;
                logUnexpectedFailure(execution, failure.getCause());
                throw new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE);
            }
            executions.complete(execution, validator.validate(response, input));
        } catch (EvaluationFailure failure) { executions.fail(execution, failure); }
        catch (RuntimeException failure) {
            logUnexpectedFailure(execution, failure);
            executions.fail(execution, new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE));
        }
        return true;
    }

    private void logUnexpectedFailure(AiEvaluationExecutionService.Execution execution, Throwable failure) {
        log.warn("Unexpected AI evaluation failure: outboxId={}, evaluationId={}, taskId={}, exceptionType={}",
                execution.outboxId(), execution.evaluationId(), execution.taskId(), failure.getClass().getName());
    }
}
