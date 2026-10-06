package com.fairplay.ai.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public record AiEvaluationResponse(Long id, Long taskId, Long approvalId, Status status, BigDecimal score,
        List<Criterion> criteria, String reason, List<Evidence> evidence, List<String> unverified,
        FailureCode failureCode, String model, String promptVersion, String rubricVersion,
        OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    public enum Status { PENDING, PROCESSING, COMPLETED, NEEDS_REVIEW }
    public enum FailureCode {
        EVALUATION_INPUT_INSUFFICIENT, INPUT_FORMAT_UNSUPPORTED, DOCUMENT_UNREADABLE,
        INPUT_LIMIT_EXCEEDED, UPSTREAM_UNAVAILABLE, OUTPUT_VALIDATION_FAILED
    }
    public enum CriterionCode {
        REQUIREMENT_FULFILLMENT(40), ACCURACY_CONSISTENCY(30), EVIDENCE_SUPPORT(20), CLARITY_USABILITY(10);
        private final int maxPoints;
        CriterionCode(int maxPoints) { this.maxPoints = maxPoints; }
        public int maxPoints() { return maxPoints; }
    }
    public record Criterion(CriterionCode code, Integer level, Integer maxPoints, BigDecimal points,
                            String reason, List<Evidence> evidence) {}
    public enum SourceType { TEXT, FILE }
    public enum EvidenceKind { TEXT_QUOTE, PAGE_OBSERVATION }
    public record Evidence(Long deliverableId, SourceType sourceType, EvidenceKind kind,
                           String quote, String observation, Location location) {}
    public record Location(Integer page, String section, Integer slide, String sheetName, String cellRange) {}
}
