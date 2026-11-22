package com.fairplay.ai.service;

import com.fairplay.ai.client.ReviewFailure;
import com.fairplay.ai.config.AiReviewProperties;
import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import com.fairplay.ai.dto.AiReviewResponse.Status;
import com.fairplay.ai.entity.TaskAiReview;
import com.fairplay.ai.repository.TaskAiReviewRepository;
import com.fairplay.common.api.ApiException;
import com.fairplay.task.entity.Task;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class AiReviewExecutionService {
    private final TaskAiReviewRepository taskAiReviewRepository;
    private final TaskRepository taskRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final AiReviewPolicy aiReviewPolicy;
    private final AiReviewProperties aiReviewProperties;
    private final Clock clock;
    private final JsonMapper jsonMapper;

    public record Execution(Long reviewId, Long taskId) {}
    private record LockedReview(Task task, TaskAiReview review) {}

    @Transactional
    public Execution claim() {
        if (!aiReviewProperties.isEnabled()) {
            return null;
        }
        var candidateReviewIds = taskAiReviewRepository.findIdsByStatus(Status.PENDING, PageRequest.of(0, 1));
        if (candidateReviewIds.isEmpty()) {
            return null;
        }
        LockedReview lockedReview = lockReview(candidateReviewIds.get(0));
        if (lockedReview == null || lockedReview.review().getStatus() != Status.PENDING) {
            return null;
        }
        if (!prepareCallOrFailReview(lockedReview)) {
            return null;
        }
        lockedReview.review().start(now());
        return new Execution(lockedReview.review().getId(), lockedReview.task().getId());
    }

    @Transactional
    public Duration authorizeCall(Execution execution) {
        LockedReview lockedReview = lockReview(execution.reviewId());
        if (lockedReview == null || lockedReview.review().getStatus() != Status.PROCESSING
                || !prepareCallOrFailReview(lockedReview)) {
            return null;
        }
        Duration remainingTimeout = Duration.between(now(),
                lockedReview.review().getCreatedAt().plus(aiReviewProperties.getExecutionTimeout()));
        return remainingTimeout.compareTo(aiReviewProperties.getRequestTimeout()) < 0
                ? remainingTimeout : aiReviewProperties.getRequestTimeout();
    }

    private boolean prepareCallOrFailReview(LockedReview lockedReview) {
        TaskAiReview review = lockedReview.review();
        LocalDateTime now = now();
        if (expireIfTimedOut(review, now)) {
            return false;
        }
        if (!review.isCurrent()) {
            review.fail(FailureCode.REVIEW_INPUT_CHANGED, null, now);
            return false;
        }
        try {
            if (!aiReviewProperties.isEnabled()) {
                throw ApiException.forbidden();
            }
            aiReviewPolicy.requireAssignee(lockedReview.task(), review.getRequestedBy());
            aiReviewPolicy.requireExecutable(lockedReview.task());
            return true;
        } catch (ApiException noLongerExecutable) {
            review.fail(FailureCode.REVIEW_NOT_EXECUTABLE, null, now);
            return false;
        }
    }

    @Transactional
    public void failPreparation(Execution execution, ReviewFailure failure) {
        LockedReview lockedReview = lockProcessingReview(execution);
        if (lockedReview == null) {
            return;
        }
        if (expireIfTimedOut(lockedReview.review(), now())) {
            return;
        }
        lockedReview.review().fail(lockedReview.review().isCurrent() ? failure.getCode() : FailureCode.REVIEW_INPUT_CHANGED,
                lockedReview.review().isCurrent() ? failure.getDeliverableId() : null, now());
    }

    @Transactional
    public void finish(Execution execution, ReviewResultValidator.ValidatedResult result) {
        LockedReview lockedReview = lockProcessingReview(execution);
        if (lockedReview == null || expireIfTimedOut(lockedReview.review(), now())) {
            return;
        }
        if (result.status() == Status.FAILED) {
            lockedReview.review().fail(result.failureCode(), result.failureDeliverableId(), now());
            return;
        }
        try {
            lockedReview.review().complete(jsonMapper.writeValueAsString(result.feedback()), now());
        } catch (JacksonException failure) {
            throw new IllegalStateException("AI 검토 결과를 저장하지 못했습니다.", failure);
        }
    }

    @Transactional
    public void fail(Execution execution, ReviewFailure failure) {
        LockedReview lockedReview = lockProcessingReview(execution);
        if (lockedReview == null || expireIfTimedOut(lockedReview.review(), now())) {
            return;
        }
        lockedReview.review().fail(failure.getCode(), failure.getDeliverableId(), now());
    }

    @Transactional(readOnly = true)
    public List<Long> expiredIds() {
        return taskAiReviewRepository.findExpiredIds(List.of(Status.PENDING, Status.PROCESSING),
                now().minus(aiReviewProperties.getExecutionTimeout()), PageRequest.of(0, 100));
    }

    @Transactional
    public void expireOne(Long reviewId) {
        LockedReview lockedReview = lockReview(reviewId);
        if (lockedReview != null) {
            expireIfTimedOut(lockedReview.review(), now());
        }
    }

    @Transactional
    public void recoverInterrupted() {
        List<Long> interruptedReviewIds;
        do {
            interruptedReviewIds = taskAiReviewRepository.findIdsByStatus(Status.PROCESSING, PageRequest.of(0, 100));
            for (Long reviewId : interruptedReviewIds) {
                LockedReview lockedReview = lockReview(reviewId);
                if (lockedReview != null && lockedReview.review().getStatus() == Status.PROCESSING
                        && !expireIfTimedOut(lockedReview.review(), now())) {
                    lockedReview.review().fail(FailureCode.REVIEW_INTERRUPTED, null, now());
                }
            }
        } while (!interruptedReviewIds.isEmpty());
    }

    private LockedReview lockProcessingReview(Execution execution) {
        LockedReview lockedReview = lockReview(execution.reviewId());
        return lockedReview != null && lockedReview.review().getStatus() == Status.PROCESSING
                ? lockedReview : null;
    }

    private LockedReview lockReview(Long reviewId) {
        Long taskId = taskAiReviewRepository.findTaskIdById(reviewId).orElse(null);
        if (taskId == null) {
            return null;
        }
        Long teamId = taskRepository.findTeamIdById(taskId).orElse(null);
        if (teamId == null) {
            return null;
        }
        teamLifecycleGuard.acquireSharedTeamLock(teamId);
        Task task = taskRepository.findByIdForUpdate(taskId).orElse(null);
        if (task == null) {
            return null;
        }
        return taskAiReviewRepository.findById(reviewId).map(review -> new LockedReview(task, review)).orElse(null);
    }

    private boolean expireIfTimedOut(TaskAiReview review, LocalDateTime now) {
        if (review.isActive() && !now.isBefore(review.getCreatedAt().plus(aiReviewProperties.getExecutionTimeout()))) {
            review.fail(FailureCode.REVIEW_TIMEOUT, null, now);
            return true;
        }
        return false;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
}
