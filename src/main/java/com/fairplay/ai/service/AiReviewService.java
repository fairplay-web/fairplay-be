package com.fairplay.ai.service;

import com.fairplay.ai.config.AiReviewProperties;
import com.fairplay.ai.dto.AiReviewResponse;
import com.fairplay.ai.dto.AiReviewResponse.Feedback;
import com.fairplay.ai.dto.AiReviewResponse.Status;
import com.fairplay.ai.entity.TaskAiReview;
import com.fairplay.ai.exception.AiReviewException;
import com.fairplay.ai.repository.TaskAiReviewRepository;
import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.repository.TaskApprovalRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class AiReviewService {
    private final TaskRepository taskRepository;
    private final TaskAiReviewRepository reviewRepository;
    private final TaskApprovalRepository approvalRepository;
    private final MembershipAccess membershipAccess;
    private final TeamLifecycleGuard lifecycleGuard;
    private final AiReviewPolicy reviewPolicy;
    private final ReviewInputService inputService;
    private final AiReviewProperties properties;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public record Submission(AiReviewResponse response, boolean created) {}

    public Submission request(UUID userId, Long taskId) {
        lifecycleGuard.workForTask(taskId);
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        reviewPolicy.requireAssignee(task, userId);
        reviewPolicy.requireExecutable(task);
        if (!properties.isEnabled()) throw AiReviewException.unavailable();
        OffsetDateTime now = OffsetDateTime.now(clock);
        TaskAiReview existing = reviewRepository.findByTaskId(taskId).orElse(null);
        expire(existing, now);
        if (existing != null && existing.isCurrent() && (existing.getStatus() == Status.COMPLETED || existing.isActive())) {
            return new Submission(response(existing), false);
        }
        if (existing != null && existing.isActive()) throw AiReviewException.inProgress();
        if (existing != null && now.isBefore(existing.getCreatedAt().plus(properties.getNewRunInterval()))) {
            throw AiReviewException.rateLimited();
        }
        inputService.validateSubmission(taskId);
        if (existing != null) {
            reviewRepository.delete(existing);
            reviewRepository.flush();
        }
        TaskAiReview submitted = reviewRepository.saveAndFlush(new TaskAiReview(taskId, userId, now));
        return new Submission(response(submitted), true);
    }

    public AiReviewResponse get(UUID userId, Long taskId) {
        lifecycleGuard.workForTask(taskId);
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        UUID reviewerId = task.getCompletionReviewerId();
        if (task.getStatus() == TaskStatus.PENDING_APPROVAL) {
            reviewerId = approvalRepository.findFirstByTaskIdOrderByRequestedAtDescIdDesc(taskId)
                    .filter(approval -> approval.getStatus() == ApprovalStatus.PENDING)
                    .map(approval -> approval.getReviewerId()).orElse(null);
        }
        if (!reviewPolicy.isAssignee(taskId, userId) && !userId.equals(reviewerId)) throw ApiException.forbidden();
        TaskAiReview review = reviewRepository.findByTaskId(taskId).orElseThrow(AiReviewException::notFound);
        expire(review, OffsetDateTime.now(clock));
        return response(review);
    }

    private void expire(TaskAiReview review, OffsetDateTime now) {
        if (review != null && review.isActive() && !now.isBefore(review.getCreatedAt().plus(properties.getExecutionTimeout()))) {
            review.fail(AiReviewResponse.FailureCode.REVIEW_TIMEOUT, null, now);
        }
    }

    private AiReviewResponse response(TaskAiReview review) {
        Feedback feedback = review.getStatus() == Status.COMPLETED ? readFeedback(review) : null;
        return new AiReviewResponse(review.getId(), review.getTaskId(), review.getStatus(), review.isCurrent(),
                feedback == null ? null : feedback.summary(), feedback == null ? List.of() : feedback.strengths(),
                feedback == null ? List.of() : feedback.improvements(), feedback == null ? List.of() : feedback.limitations(),
                review.getFailureCode(), review.getFailureDeliverableId(), review.getCreatedAt(), review.getUpdatedAt());
    }

    private Feedback readFeedback(TaskAiReview review) {
        try { return objectMapper.readValue(review.getResultJson(), Feedback.class); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("저장된 AI 검토 결과 형식을 확인해주세요.", failure); }
    }
}
