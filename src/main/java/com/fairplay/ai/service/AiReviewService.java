package com.fairplay.ai.service;

import com.fairplay.ai.config.AiReviewProperties;
import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import com.fairplay.ai.dto.AiReviewResponse.Feedback;
import com.fairplay.ai.dto.AiReviewResponse.Status;
import com.fairplay.ai.dto.AiReviewResponse;
import com.fairplay.ai.entity.TaskAiReview;
import com.fairplay.ai.exception.AiReviewException;
import com.fairplay.ai.repository.TaskAiReviewRepository;
import com.fairplay.task.entity.Task;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
@Transactional
public class AiReviewService {
    private final TaskRepository taskRepository;
    private final TaskAiReviewRepository taskAiReviewRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final AiReviewPolicy aiReviewPolicy;
    private final ReviewInputService reviewInputService;
    private final AiReviewProperties aiReviewProperties;
    private final Clock clock;
    private final JsonMapper jsonMapper;

    public record Submission(AiReviewResponse response, boolean created) {}

    public Submission request(UUID userId, Long taskId) {
        teamLifecycleGuard.acquireSharedTeamLockForTask(taskId);
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        aiReviewPolicy.requireAssignee(task, userId);
        aiReviewPolicy.requireExecutable(task);
        if (!aiReviewProperties.isEnabled()) {
            throw AiReviewException.unavailable();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        TaskAiReview existingReview = taskAiReviewRepository.findByTaskId(taskId).orElse(null);
        expireIfTimedOut(existingReview, now);
        boolean canReuseExistingReview = existingReview != null && existingReview.isCurrent()
                && (existingReview.getStatus() == Status.COMPLETED || existingReview.isActive());
        if (canReuseExistingReview) {
            return new Submission(response(existingReview), false);
        }
        if (existingReview != null && existingReview.isActive()) {
            throw AiReviewException.inProgress();
        }
        reviewInputService.validateSubmission(taskId);
        if (existingReview != null) {
            taskAiReviewRepository.delete(existingReview);
            taskAiReviewRepository.flush();
        }
        TaskAiReview submittedReview = taskAiReviewRepository.saveAndFlush(new TaskAiReview(taskId, userId, now));
        return new Submission(response(submittedReview), true);
    }

    public AiReviewResponse get(UUID userId, Long taskId) {
        teamLifecycleGuard.acquireSharedTeamLockForTask(taskId);
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        aiReviewPolicy.requireAssignee(task, userId);
        TaskAiReview review = taskAiReviewRepository.findByTaskId(taskId).orElseThrow(AiReviewException::notFound);
        expireIfTimedOut(review, LocalDateTime.now(clock));
        return response(review);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidateForTaskInputChange(Long taskId, LocalDateTime changedAt) {
        taskAiReviewRepository.invalidateCurrentInput(taskId, changedAt);
    }

    private void expireIfTimedOut(TaskAiReview review, LocalDateTime now) {
        if (review != null && review.isActive()
                && !now.isBefore(review.getCreatedAt().plus(aiReviewProperties.getExecutionTimeout()))) {
            review.fail(FailureCode.REVIEW_TIMEOUT, null, now);
        }
    }

    private AiReviewResponse response(TaskAiReview review) {
        Feedback feedback = review.getStatus() == Status.COMPLETED ? readFeedback(review) : null;
        return new AiReviewResponse(review.getId(), review.getTaskId(), review.getStatus(), review.isCurrent(),
                feedback == null ? null : feedback.summary(), feedback == null ? List.of() : feedback.strengths(),
                feedback == null ? List.of() : feedback.findings(), feedback == null ? List.of() : feedback.limitations(),
                feedback == null ? List.of() : feedback.reviewedSources(), review.getCompletedAt(),
                review.getFailureCode(), review.getFailureDeliverableId(), review.getCreatedAt(), review.getUpdatedAt());
    }

    private Feedback readFeedback(TaskAiReview review) {
        try {
            return jsonMapper.readValue(review.getResultJson(), Feedback.class);
        } catch (JacksonException failure) {
            throw new IllegalStateException("저장된 AI 검토 결과 형식을 확인해주세요.", failure);
        }
    }
}
