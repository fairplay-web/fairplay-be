package com.fairplay.ai.service;

import com.fairplay.ai.client.ReviewFailure;
import com.fairplay.ai.client.ReviewInput;
import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import com.fairplay.ai.dto.AiReviewResponse.Feedback;
import com.fairplay.ai.dto.AiReviewResponse.Improvement;
import com.fairplay.ai.dto.AiReviewResponse.Reference;
import com.fairplay.ai.dto.AiReviewResponse.Status;
import com.fairplay.ai.dto.AiReviewResponse.Strength;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class ReviewResultValidator {
    private final ObjectMapper objectMapper;
    public ReviewResultValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }
    public record ModelResult(Status status, String summary, List<Strength> strengths, List<Improvement> improvements,
                              List<String> limitations, FailureCode failureCode, Long failureDeliverableId) {}
    public record ValidatedResult(Status status, Feedback feedback, FailureCode failureCode, Long failureDeliverableId) {}

    public ValidatedResult validate(String output, ReviewInput input) {
        ModelResult result;
        try { result = objectMapper.readValue(output, ModelResult.class); }
        catch (JsonProcessingException | IllegalArgumentException invalid) { throw invalidResponse(); }
        if (result == null || result.strengths() == null || result.improvements() == null || result.limitations() == null) {
            throw invalidResponse();
        }
        Map<Long, ReviewInput.Source> sources = input.sources().stream().collect(Collectors.toMap(ReviewInput.Source::id, Function.identity()));
        if (result.status() == Status.FAILED) {
            if (result.summary() != null || !result.strengths().isEmpty() || !result.improvements().isEmpty()
                    || !result.limitations().isEmpty() || result.failureCode() != FailureCode.DOCUMENT_UNREADABLE
                    || (result.failureDeliverableId() != null && !sources.containsKey(result.failureDeliverableId()))) {
                throw invalidResponse();
            }
            return new ValidatedResult(Status.FAILED, null, result.failureCode(), result.failureDeliverableId());
        }
        if (result.status() != Status.COMPLETED || !hasText(result.summary())
                || result.failureCode() != null || result.failureDeliverableId() != null) throw invalidResponse();
        for (Strength strength : result.strengths()) {
            if (strength == null || !hasText(strength.message()) || strength.references() == null || strength.references().isEmpty()) {
                throw invalidResponse();
            }
            validateReferences(strength.references(), sources);
        }
        for (Improvement improvement : result.improvements()) {
            if (improvement == null || improvement.type() == null || !hasText(improvement.issue())
                    || !hasText(improvement.suggestion()) || improvement.references() == null) throw invalidResponse();
            validateReferences(improvement.references(), sources);
        }
        if (result.limitations().stream().anyMatch(value -> !hasText(value))) throw invalidResponse();
        return new ValidatedResult(Status.COMPLETED,
                new Feedback(result.summary(), result.strengths(), result.improvements(), result.limitations()), null, null);
    }

    private void validateReferences(List<Reference> references, Map<Long, ReviewInput.Source> sources) {
        for (Reference reference : references) {
            if (reference == null || reference.deliverableId() == null) throw invalidResponse();
            ReviewInput.Source source = sources.get(reference.deliverableId());
            if (source == null) throw invalidResponse();
            if ((!hasText(reference.quote()) && !hasText(reference.observation()))
                    || isBlankValue(reference.quote()) || isBlankValue(reference.observation()) || isBlankValue(reference.location())) {
                throw new ReviewFailure(FailureCode.INVALID_REVIEW_RESPONSE, source.id());
            }
            if (source.type() == DeliverableType.TEXT && reference.quote() != null
                    && !normalizeNewlines(source.text()).contains(normalizeNewlines(reference.quote()))) {
                throw new ReviewFailure(FailureCode.INVALID_REVIEW_RESPONSE, source.id());
            }
        }
    }
    private boolean hasText(String value) { return value != null && !value.isBlank(); }
    private boolean isBlankValue(String value) { return value != null && value.isBlank(); }
    private String normalizeNewlines(String value) { return value.replace("\r\n", "\n").replace('\r', '\n'); }
    private ReviewFailure invalidResponse() { return new ReviewFailure(FailureCode.INVALID_REVIEW_RESPONSE); }
}
