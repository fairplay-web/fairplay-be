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
    private final TaskAiReviewRepository reviewRepository;
    private final TaskRepository taskRepository;
    private final TeamLifecycleGuard lifecycleGuard;
    private final AiReviewPolicy reviewPolicy;
    private final AiReviewProperties properties;
    private final Clock clock;
    private final JsonMapper jsonMapper;

    public record Execution(Long reviewId, Long taskId) {}
    private record LockedReview(Task task, TaskAiReview review) {}

    @Transactional
    public Execution claim() {
        if (!properties.isEnabled()) return null;
        var candidates = reviewRepository.findIdsByStatus(Status.PENDING, PageRequest.of(0, 1));
        if (candidates.isEmpty()) return null;
        LockedReview locked = lock(candidates.get(0));
        if (locked == null || locked.review().getStatus() != Status.PENDING) return null;
        if (!prepareCall(locked)) return null;
        locked.review().start(now());
        return new Execution(locked.review().getId(), locked.task().getId());
    }

    @Transactional
    public Duration authorizeCall(Execution execution) {
        LockedReview locked = lock(execution.reviewId());
        if (locked == null || locked.review().getStatus() != Status.PROCESSING || !prepareCall(locked)) return null;
        Duration remaining = Duration.between(now(), locked.review().getCreatedAt().plus(properties.getExecutionTimeout()));
        return remaining.compareTo(properties.getRequestTimeout()) < 0 ? remaining : properties.getRequestTimeout();
    }

    private boolean prepareCall(LockedReview locked) {
        TaskAiReview review = locked.review();
        LocalDateTime now = now();
        if (expire(review, now)) return false;
        if (review.getReviewPolicyVersion() != AiReviewPolicy.CURRENT_VERSION) {
            review.fail(FailureCode.REVIEW_INTERRUPTED, null, now);
            return false;
        }
        if (!review.isCurrent()) { review.fail(FailureCode.REVIEW_INPUT_CHANGED, null, now); return false; }
        try {
            if (!properties.isEnabled()) throw ApiException.forbidden();
            reviewPolicy.requireAssignee(locked.task(), review.getRequestedBy());
            reviewPolicy.requireExecutable(locked.task());
            return true;
        } catch (ApiException noLongerExecutable) {
            review.fail(FailureCode.REVIEW_NOT_EXECUTABLE, null, now);
            return false;
        }
    }

    @Transactional
    public void failPreparation(Execution execution, ReviewFailure failure) {
        LockedReview locked = active(execution);
        if (locked == null) return;
        if (expire(locked.review(), now())) return;
        locked.review().fail(locked.review().isCurrent() ? failure.getCode() : FailureCode.REVIEW_INPUT_CHANGED,
                locked.review().isCurrent() ? failure.getDeliverableId() : null, now());
    }

    @Transactional
    public void finish(Execution execution, ReviewResultValidator.ValidatedResult result) {
        LockedReview locked = active(execution);
        if (locked == null || expire(locked.review(), now())) return;
        if (result.status() == Status.FAILED) locked.review().fail(result.failureCode(), result.failureDeliverableId(), now());
        else {
            try { locked.review().complete(jsonMapper.writeValueAsString(result.feedback()), now()); }
            catch (JacksonException failure) { throw new IllegalStateException("AI 검토 결과를 저장하지 못했습니다.", failure); }
        }
    }

    @Transactional
    public void fail(Execution execution, ReviewFailure failure) {
        LockedReview locked = active(execution);
        if (locked == null || expire(locked.review(), now())) return;
        locked.review().fail(failure.getCode(), failure.getDeliverableId(), now());
    }

    @Transactional(readOnly = true)
    public List<Long> expiredIds() {
        return reviewRepository.findExpiredIds(List.of(Status.PENDING, Status.PROCESSING), now().minus(properties.getExecutionTimeout()), PageRequest.of(0, 100));
    }

    @Transactional
    public void expireOne(Long reviewId) {
        LockedReview locked = lock(reviewId);
        if (locked != null) expire(locked.review(), now());
    }

    @Transactional
    public void recoverInterrupted() {
        List<Long> interrupted;
        do {
            interrupted = reviewRepository.findIdsByStatus(Status.PROCESSING, PageRequest.of(0, 100));
            for (Long reviewId : interrupted) {
                LockedReview locked = lock(reviewId);
                if (locked != null && locked.review().getStatus() == Status.PROCESSING && !expire(locked.review(), now())) {
                    locked.review().fail(FailureCode.REVIEW_INTERRUPTED, null, now());
                }
            }
        } while (!interrupted.isEmpty());
    }

    private LockedReview active(Execution execution) {
        LockedReview locked = lock(execution.reviewId());
        return locked != null && locked.review().getStatus() == Status.PROCESSING ? locked : null;
    }

    private LockedReview lock(Long reviewId) {
        Long taskId = reviewRepository.findTaskIdById(reviewId).orElse(null);
        if (taskId == null) return null;
        Long teamId = taskRepository.findTeamIdById(taskId).orElse(null);
        if (teamId == null) return null;
        lifecycleGuard.work(teamId);
        Task task = taskRepository.findByIdForUpdate(taskId).orElse(null);
        if (task == null) return null;
        return reviewRepository.findById(reviewId).map(review -> new LockedReview(task, review)).orElse(null);
    }

    private boolean expire(TaskAiReview review, LocalDateTime now) {
        if (review.isActive() && !now.isBefore(review.getCreatedAt().plus(properties.getExecutionTimeout()))) {
            review.fail(FailureCode.REVIEW_TIMEOUT, null, now);
            return true;
        }
        return false;
    }
    private LocalDateTime now() { return LocalDateTime.now(clock); }
}
