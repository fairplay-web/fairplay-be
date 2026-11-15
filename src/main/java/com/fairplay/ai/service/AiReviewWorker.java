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
    private final AiReviewExecutionService aiReviewExecutionService;
    private final ReviewInputService reviewInputService;
    private final ReviewResultValidator reviewResultValidator;
    private final OpenAiReviewClient openAiReviewClient;
    private final AiReviewProperties aiReviewProperties;
    private final ThreadPoolTaskExecutor aiReviewExecutor;

    public AiReviewWorker(
            AiReviewExecutionService aiReviewExecutionService,
            ReviewInputService reviewInputService,
            ReviewResultValidator reviewResultValidator,
            OpenAiReviewClient openAiReviewClient,
            AiReviewProperties aiReviewProperties,
            @Qualifier("aiReviewExecutor") ThreadPoolTaskExecutor aiReviewExecutor) {
        this.aiReviewExecutionService = aiReviewExecutionService;
        this.reviewInputService = reviewInputService;
        this.reviewResultValidator = reviewResultValidator;
        this.openAiReviewClient = openAiReviewClient;
        this.aiReviewProperties = aiReviewProperties;
        this.aiReviewExecutor = aiReviewExecutor;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterrupted() { aiReviewExecutionService.recoverInterrupted(); }

    @Scheduled(scheduler = "aiReviewScheduler", initialDelayString = "${app.ai-review.poll-delay:1000}",
            fixedDelayString = "${app.ai-review.poll-delay:1000}")
    public void dispatch() {
        for (Long reviewId : aiReviewExecutionService.expiredIds()) aiReviewExecutionService.expireOne(reviewId);
        if (!aiReviewProperties.isEnabled() || aiReviewExecutor.getActiveCount() != 0) return;
        try { aiReviewExecutor.execute(this::processOne); }
        catch (TaskRejectedException busy) { /* 다음 주기에 다시 확인하며 실행을 미리 선점하지 않는다. */ }
    }

    public boolean processOne() {
        var execution = aiReviewExecutionService.claim();
        if (execution == null) return false;
        ReviewInput input;
        try { input = reviewInputService.load(execution.taskId()); }
        catch (ReviewFailure failure) { aiReviewExecutionService.failPreparation(execution, failure); return true; }
        catch (RuntimeException failure) { logFailure(execution, failure); aiReviewExecutionService.failPreparation(execution, new ReviewFailure(FailureCode.DOCUMENT_UNREADABLE)); return true; }
        Duration timeout = aiReviewExecutionService.authorizeCall(execution);
        if (timeout == null) return true;
        try { aiReviewExecutionService.finish(execution, reviewResultValidator.validate(openAiReviewClient.review(input, timeout), input)); }
        catch (ReviewFailure failure) { aiReviewExecutionService.fail(execution, failure); }
        catch (RuntimeException failure) { logFailure(execution, failure); aiReviewExecutionService.fail(execution, new ReviewFailure(FailureCode.UPSTREAM_UNAVAILABLE)); }
        return true;
    }

    private void logFailure(AiReviewExecutionService.Execution execution, RuntimeException failure) {
        log.error("AI 검토 처리 실패 reviewId={} taskId={} exception={}", execution.reviewId(), execution.taskId(), failure.getClass().getName());
    }
}
