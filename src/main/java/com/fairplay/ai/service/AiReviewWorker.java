package com.fairplay.ai.service;

import com.fairplay.ai.client.OpenAiReviewClient;
import com.fairplay.ai.client.ReviewFailure;
import com.fairplay.ai.client.ReviewInput;
import com.fairplay.ai.config.AiReviewProperties;
import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

@Component
public class AiReviewWorker {
    private static final Logger log = LoggerFactory.getLogger(AiReviewWorker.class);
    private final AiReviewExecutionService executionService;
    private final ReviewInputService inputService;
    private final ReviewResultValidator resultValidator;
    private final OpenAiReviewClient reviewClient;
    private final AiReviewProperties properties;
    private final ThreadPoolTaskExecutor executor;

    public AiReviewWorker(AiReviewExecutionService executionService, ReviewInputService inputService, ReviewResultValidator resultValidator,
                          OpenAiReviewClient reviewClient, AiReviewProperties properties, @Qualifier("aiReviewExecutor") ThreadPoolTaskExecutor executor) {
        this.executionService = executionService;
        this.inputService = inputService;
        this.resultValidator = resultValidator;
        this.reviewClient = reviewClient;
        this.properties = properties;
        this.executor = executor;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterrupted() { executionService.recoverInterrupted(); }

    @Scheduled(scheduler = "aiReviewScheduler", initialDelayString = "${app.ai-review.poll-delay:1000}",
            fixedDelayString = "${app.ai-review.poll-delay:1000}")
    public void dispatch() {
        for (Long reviewId : executionService.expiredIds()) executionService.expireOne(reviewId);
        if (!properties.isEnabled() || executor.getActiveCount() != 0) return;
        try { executor.execute(this::processOne); }
        catch (TaskRejectedException busy) { /* 다음 주기에 다시 확인하며 실행을 미리 선점하지 않는다. */ }
    }

    public boolean processOne() {
        var execution = executionService.claim();
        if (execution == null) return false;
        ReviewInput input;
        try { input = inputService.load(execution.taskId()); }
        catch (ReviewFailure failure) { executionService.failPreparation(execution, failure); return true; }
        catch (RuntimeException failure) { logFailure(execution, failure); executionService.failPreparation(execution, new ReviewFailure(FailureCode.DOCUMENT_UNREADABLE)); return true; }
        Duration timeout = executionService.authorizeCall(execution);
        if (timeout == null) return true;
        try { executionService.finish(execution, resultValidator.validate(reviewClient.review(input, timeout), input)); }
        catch (ReviewFailure failure) { executionService.fail(execution, failure); }
        catch (RuntimeException failure) { logFailure(execution, failure); executionService.fail(execution, new ReviewFailure(FailureCode.UPSTREAM_UNAVAILABLE)); }
        return true;
    }

    private void logFailure(AiReviewExecutionService.Execution execution, RuntimeException failure) {
        log.error("AI 검토 처리 실패 reviewId={} taskId={} exception={}", execution.reviewId(), execution.taskId(), failure.getClass().getName());
    }
}
