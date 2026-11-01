package com.fairplay.ai.dto;

import com.fairplay.deliverable.entity.DeliverableType;
import java.time.LocalDateTime;
import java.util.List;

public record AiReviewResponse(Long id, Long taskId, Status status, boolean isCurrent, String summary,
        List<Strength> strengths, List<Finding> findings, List<String> limitations,
        List<ReviewedSource> reviewedSources, LocalDateTime completedAt,
        FailureCode failureCode, Long failureDeliverableId, LocalDateTime createdAt, LocalDateTime updatedAt) {
    public enum Status { PENDING, PROCESSING, COMPLETED, FAILED }
    public enum FailureCode {
        REVIEW_INPUT_CHANGED, REVIEW_NOT_EXECUTABLE, UNSUPPORTED_REVIEW_FORMAT, DOCUMENT_UNREADABLE,
        UPSTREAM_UNAVAILABLE, REVIEW_TIMEOUT, INVALID_REVIEW_RESPONSE, REVIEW_INTERRUPTED
    }
    public enum FindingType { ISSUE, SUGGESTION, QUESTION }
    public record Strength(String message, List<Reference> references) {}
    public record Finding(FindingType type, String title, String description, String action,
                          String requirementQuote, List<Reference> references) {}
    public record ReviewedSource(Long deliverableId, String title, DeliverableType type, Long version) {}
    public record Reference(Long deliverableId, String quote, String observation, String location) {}
    public record Feedback(String summary, List<Strength> strengths, List<Finding> findings, List<String> limitations,
                           List<ReviewedSource> reviewedSources) {}
}
