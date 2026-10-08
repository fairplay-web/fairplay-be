package com.fairplay.ai.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.client.EvaluationInput;
import com.fairplay.ai.dto.AiEvaluationResponse.Criterion;
import com.fairplay.ai.dto.AiEvaluationResponse.CriterionCode;
import com.fairplay.ai.dto.AiEvaluationResponse.Evidence;
import com.fairplay.ai.dto.AiEvaluationResponse.EvidenceKind;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.dto.AiEvaluationResponse.SourceType;
import com.fairplay.ai.dto.AiEvaluationResponse.Status;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class EvaluationResultValidator {
    private final ObjectMapper strictMapper;
    public EvaluationResultValidator(ObjectMapper mapper) {
        strictMapper = mapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        strictMapper.getFactory().enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }
    public record ModelCriterion(CriterionCode code, Integer level, String reason, List<Evidence> evidence) {}
    public record ModelResult(Status status, List<ModelCriterion> criteria, String reason,
                              List<Evidence> evidence, List<String> unverified, FailureCode failureCode) {}
    public record ValidatedResult(Status status, BigDecimal score, List<Criterion> criteria, String reason,
                                  List<Evidence> evidence, List<String> unverified, FailureCode failureCode) {}

    public ValidatedResult validate(String json, EvaluationInput input) {
        try {
            if (json == null || json.length() > 100000) throw invalid();
            validateJsonTypes(strictMapper.readTree(json));
            ModelResult result = strictMapper.readValue(json, ModelResult.class);
            if (result == null || (result.status() != Status.COMPLETED && result.status() != Status.NEEDS_REVIEW)
                    || !validText(result.reason(), 4000) || result.criteria() == null
                    || result.unverified() == null || result.unverified().size() > 30
                    || result.unverified().stream().anyMatch(text -> !validText(text, 2000))) throw invalid();
            if (result.status() == Status.COMPLETED) {
                if (result.failureCode() != null || result.criteria().size() != 4) throw invalid();
            } else if (result.failureCode() == null || !Set.of(FailureCode.EVALUATION_INPUT_INSUFFICIENT,
                    FailureCode.INPUT_FORMAT_UNSUPPORTED, FailureCode.DOCUMENT_UNREADABLE,
                    FailureCode.INPUT_LIMIT_EXCEEDED).contains(result.failureCode())) throw invalid();
            Map<Long, SourceType> sources = input.sources().stream()
                    .collect(Collectors.toMap(EvaluationInput.Source::id, EvaluationInput.Source::type));
            validateEvidence(result.evidence(), sources);
            EnumSet<CriterionCode> seen = EnumSet.noneOf(CriterionCode.class);
            List<Criterion> criteria = new ArrayList<>();
            BigDecimal score = BigDecimal.ZERO;
            for (ModelCriterion criterion : result.criteria()) {
                if (criterion == null || criterion.code() == null || !seen.add(criterion.code())
                        || !validText(criterion.reason(), 2000)
                        || (criterion.level() == null && result.status() == Status.COMPLETED)
                        || (criterion.level() != null && (criterion.level() < 0 || criterion.level() > 4))) throw invalid();
                validateEvidence(criterion.evidence(), sources);
                BigDecimal points = criterion.level() == null ? null : BigDecimal.valueOf(criterion.code().maxPoints())
                        .multiply(BigDecimal.valueOf(criterion.level())).divide(BigDecimal.valueOf(4));
                if (points != null) score = score.add(points);
                criteria.add(new Criterion(criterion.code(), criterion.level(), criterion.code().maxPoints(), points,
                        criterion.reason(), criterion.evidence()));
            }
            criteria.sort(java.util.Comparator.comparing(Criterion::code));
            return new ValidatedResult(result.status(), result.status() == Status.COMPLETED ? score : null,
                    List.copyOf(criteria), result.reason(), result.evidence(), result.unverified(), result.failureCode());
        } catch (EvaluationFailure exception) { throw exception; }
        catch (Exception exception) { throw invalid(); }
    }

    private void validateJsonTypes(JsonNode result) {
        keys(result, Set.of("status", "criteria", "reason", "evidence", "unverified", "failureCode"));
        if (!result.path("status").isTextual() || !result.path("reason").isTextual()
                || !result.path("criteria").isArray() || !result.path("unverified").isArray()
                || !(result.path("failureCode").isNull() || result.path("failureCode").isTextual())) throw invalid();
        for (JsonNode text : result.path("unverified")) if (!text.isTextual()) throw invalid();
        evidenceTypes(result.path("evidence"));
        for (JsonNode criterion : result.path("criteria")) {
            keys(criterion, Set.of("code", "level", "reason", "evidence"));
            if (!criterion.path("code").isTextual() || !criterion.path("reason").isTextual()
                    || !(criterion.path("level").isNull() || criterion.path("level").isIntegralNumber())) throw invalid();
            evidenceTypes(criterion.path("evidence"));
        }
    }
    private void evidenceTypes(JsonNode evidence) {
        if (!evidence.isArray()) throw invalid();
        for (JsonNode item : evidence) {
            keys(item, Set.of("deliverableId", "sourceType", "kind", "quote", "observation", "location"));
            if (!item.path("deliverableId").isIntegralNumber() || !item.path("sourceType").isTextual()
                    || !item.path("kind").isTextual() || !nullableString(item.path("quote"))
                    || !nullableString(item.path("observation"))) throw invalid();
            JsonNode location = item.path("location");
            if (!location.isNull()) {
                keys(location, Set.of("page", "section", "slide", "sheetName", "cellRange"));
                if (!(location.path("page").isNull() || location.path("page").isIntegralNumber())
                        || !(location.path("slide").isNull() || location.path("slide").isIntegralNumber())
                        || !nullableString(location.path("section")) || !nullableString(location.path("sheetName"))
                        || !nullableString(location.path("cellRange"))) throw invalid();
            }
        }
    }
    private boolean nullableString(JsonNode node) { return node.isNull() || node.isTextual(); }
    private void keys(JsonNode value, Set<String> expected) {
        if (value == null || !value.isObject() || value.size() != expected.size()) throw invalid();
        for (String field : expected) if (!value.has(field)) throw invalid();
    }

    private void validateEvidence(List<Evidence> evidence, Map<Long, SourceType> sources) {
        if (evidence == null || evidence.size() > 30) throw invalid();
        for (Evidence item : evidence) {
            if (item == null || item.deliverableId() == null || item.sourceType() == null
                    || sources.get(item.deliverableId()) != item.sourceType() || item.kind() == null) throw invalid();
            if (item.kind() == EvidenceKind.TEXT_QUOTE) {
                if (!validText(item.quote(), 4000) || item.observation() != null) throw invalid();
            } else if (!validText(item.observation(), 4000) || item.quote() != null) throw invalid();
            var location = item.location();
            if (location != null && ((location.page() != null && location.page() < 1)
                    || (location.slide() != null && location.slide() < 1)
                    || !optionalText(location.section(), 500) || !optionalText(location.sheetName(), 255)
                    || !optionalText(location.cellRange(), 100)
                    || (location.cellRange() != null && (location.sheetName() == null
                        || !location.cellRange().matches("[A-Z]{1,3}[1-9][0-9]*(?::[A-Z]{1,3}[1-9][0-9]*)?"))))) throw invalid();
        }
    }
    private boolean optionalText(String text, int max) { return text == null || validText(text, max); }
    private boolean validText(String text, int max) { return text != null && !text.isBlank() && text.length() <= max; }
    private EvaluationFailure invalid() { return new EvaluationFailure(FailureCode.OUTPUT_VALIDATION_FAILED); }
}
