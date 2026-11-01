package com.fairplay.ai.service;

import com.fairplay.ai.client.ReviewFailure;
import com.fairplay.ai.client.ReviewInput;
import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import com.fairplay.ai.dto.AiReviewResponse.Feedback;
import com.fairplay.ai.dto.AiReviewResponse.Finding;
import com.fairplay.ai.dto.AiReviewResponse.FindingType;
import com.fairplay.ai.dto.AiReviewResponse.ReviewedSource;
import com.fairplay.ai.dto.AiReviewResponse.Reference;
import com.fairplay.ai.dto.AiReviewResponse.Status;
import com.fairplay.ai.dto.AiReviewResponse.Strength;
import com.fairplay.deliverable.entity.DeliverableType;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ReviewResultValidator {
    private final JsonMapper jsonMapper;
    public ReviewResultValidator(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper.rebuild().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .withCoercionConfig(LogicalType.Textual, config -> config
                        .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                        .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                        .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
                .withCoercionConfig(LogicalType.Integer, config -> config
                        .setCoercion(CoercionInputShape.String, CoercionAction.Fail))
                .withCoercionConfig(LogicalType.Enum, config -> config
                        .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail))
                .build();
    }
    public record ModelResult(Status status, String summary, List<Strength> strengths, List<Finding> findings,
                              List<String> limitations, FailureCode failureCode, Long failureDeliverableId) {}
    public record ValidatedResult(Status status, Feedback feedback, FailureCode failureCode, Long failureDeliverableId) {}

    public ValidatedResult validate(String output, ReviewInput input) {
        ModelResult result;
        try { result = jsonMapper.readValue(output, ModelResult.class); }
        catch (JacksonException | IllegalArgumentException invalid) { throw invalidResponse(); }
        if (result == null || result.strengths() == null || result.findings() == null || result.limitations() == null) {
            throw invalidResponse();
        }
        Map<Long, ReviewInput.Source> sources = input.sources().stream().collect(Collectors.toMap(ReviewInput.Source::id, Function.identity()));
        if (result.status() == Status.FAILED) {
            if (result.summary() != null || !result.strengths().isEmpty() || !result.findings().isEmpty()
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
        for (Finding finding : result.findings()) {
            if (finding == null || finding.type() == null || !hasText(finding.title())
                    || !hasText(finding.description()) || !hasText(finding.action()) || finding.references() == null) {
                throw invalidResponse();
            }
            if (isBlankValue(finding.requirementQuote()) || (finding.requirementQuote() != null
                    && !normalizeNewlines(input.description()).contains(normalizeNewlines(finding.requirementQuote())))) {
                throw invalidResponse();
            }
            if (finding.type() == FindingType.ISSUE && finding.references().isEmpty() && finding.requirementQuote() == null) {
                throw invalidResponse();
            }
            validateReferences(finding.references(), sources);
        }
        if (result.limitations().stream().anyMatch(value -> !hasText(value))) throw invalidResponse();
        return new ValidatedResult(Status.COMPLETED,
                new Feedback(result.summary(), result.strengths(), result.findings(), result.limitations(),
                        input.sources().stream().map(source -> new ReviewedSource(source.id(), source.title(), source.type(), source.version())).toList()), null, null);
    }

    private void validateReferences(List<Reference> references, Map<Long, ReviewInput.Source> sources) {
        for (Reference reference : references) {
            if (reference == null || reference.deliverableId() == null) throw invalidResponse();
            ReviewInput.Source source = sources.get(reference.deliverableId());
            if (source == null) throw invalidResponse();
            if ((hasText(reference.quote()) == hasText(reference.observation()))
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
