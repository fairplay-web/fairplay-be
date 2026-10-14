package com.fairplay.ai.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record AiReviewResponse(Long id, Long taskId, Status status, boolean isCurrent, String summary,
        List<Strength> strengths, List<Improvement> improvements, List<String> limitations,
        FailureCode failureCode, Long failureDeliverableId, OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    public enum Status { PENDING, PROCESSING, COMPLETED, FAILED }
    public enum FailureCode {
        REVIEW_INPUT_CHANGED, REVIEW_NOT_EXECUTABLE, UNSUPPORTED_REVIEW_FORMAT, DOCUMENT_UNREADABLE,
        UPSTREAM_UNAVAILABLE, REVIEW_TIMEOUT, INVALID_REVIEW_RESPONSE, REVIEW_INTERRUPTED
    }
    public enum ImprovementType { ISSUE, QUESTION }
    public record Strength(String message, List<Reference> references) {}
    public record Improvement(ImprovementType type, String issue, String suggestion, List<Reference> references) {}
    public record Reference(Long deliverableId, String quote, String observation, String location) {}
    public record Feedback(String summary, List<Strength> strengths, List<Improvement> improvements, List<String> limitations) {}
}
