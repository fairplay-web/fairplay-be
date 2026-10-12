package com.fairplay.ai.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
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
import com.fairplay.ai.dto.AiEvaluationResponse.Location;
import com.fairplay.ai.dto.AiEvaluationResponse.SourceType;
import com.fairplay.ai.dto.AiEvaluationResponse.Status;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class EvaluationResultValidator {
    private final ObjectMapper strictMapper;
    public EvaluationResultValidator(ObjectMapper objectMapper) {
        strictMapper = objectMapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        strictMapper.getFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }
    public record ModelCriterion(CriterionCode code, Integer level, String reason, List<Evidence> evidence) {}
    public record ModelResult(Status status, List<ModelCriterion> criteria, String reason,
                              List<String> unverified, FailureCode failureCode) {}
    public record ValidatedResult(Status status, BigDecimal score, List<Criterion> criteria, String reason,
                                  List<String> unverified, FailureCode failureCode) {}

    public ValidatedResult validate(String json, EvaluationInput input) {
        try {
            ModelResult result = parseModelResult(json);
            validateResultContract(result);
            Map<Long, EvaluationInput.Source> sourcesById = input.sources().stream()
                    .collect(Collectors.toMap(EvaluationInput.Source::id, source -> source));
            List<Criterion> criteria = validateCriteria(result, sourcesById);
            return new ValidatedResult(result.status(), calculateTotalScore(result.status(), criteria),
                    criteria, result.reason(), result.unverified(), result.failureCode());
        } catch (EvaluationFailure exception) { throw exception; }
        catch (Exception exception) { throw invalidOutput(); }
    }

    private ModelResult parseModelResult(String json) throws JsonProcessingException {
        if (json == null || json.length() > 100000) throw invalidOutput();
        validateJsonTypes(strictMapper.readTree(json));
        return strictMapper.readValue(json, ModelResult.class);
    }

    private void validateResultContract(ModelResult result) {
        if (result == null || (result.status() != Status.COMPLETED && result.status() != Status.NEEDS_REVIEW)
                || !isValidText(result.reason(), 4000) || result.criteria() == null
                || result.unverified() == null || result.unverified().size() > 30
                || result.unverified().stream().anyMatch(text -> !isValidText(text, 2000))) throw invalidOutput();
        if (result.status() == Status.COMPLETED) {
            if (result.failureCode() != null || result.criteria().size() != 4) throw invalidOutput();
            return;
        }
        if (result.failureCode() == null || !Set.of(FailureCode.EVALUATION_INPUT_INSUFFICIENT,
                FailureCode.INPUT_FORMAT_UNSUPPORTED, FailureCode.DOCUMENT_UNREADABLE,
                FailureCode.INPUT_LIMIT_EXCEEDED).contains(result.failureCode())) throw invalidOutput();
    }

    private List<Criterion> validateCriteria(ModelResult result, Map<Long, EvaluationInput.Source> sourcesById) {
        EnumSet<CriterionCode> seenCodes = EnumSet.noneOf(CriterionCode.class);
        List<Criterion> criteria = new ArrayList<>();
        for (ModelCriterion criterion : result.criteria()) {
            if (criterion == null || criterion.code() == null || !seenCodes.add(criterion.code())
                    || !isValidText(criterion.reason(), 2000)
                    || (criterion.level() == null && result.status() == Status.COMPLETED)
                    || (criterion.level() != null && (criterion.level() < 0 || criterion.level() > 4))) throw invalidOutput();
            validateEvidence(criterion.evidence(), sourcesById);
            criteria.add(new Criterion(criterion.code(), criterion.code().maxPoints(), calculatePoints(criterion),
                    criterion.reason(), criterion.evidence()));
        }
        criteria.sort(Comparator.comparing(Criterion::code));
        return List.copyOf(criteria);
    }

    private BigDecimal calculatePoints(ModelCriterion criterion) {
        if (criterion.level() == null) return null;
        return BigDecimal.valueOf(criterion.code().maxPoints())
                .multiply(BigDecimal.valueOf(criterion.level())).divide(BigDecimal.valueOf(4));
    }

    private BigDecimal calculateTotalScore(Status status, List<Criterion> criteria) {
        if (status != Status.COMPLETED) return null;
        BigDecimal score = BigDecimal.ZERO;
        for (Criterion criterion : criteria) {
            if (criterion.points() != null) score = score.add(criterion.points());
        }
        return score;
    }

    private void validateJsonTypes(JsonNode result) {
        requireExactFields(result, Set.of("status", "criteria", "reason", "unverified", "failureCode"));
        if (!result.path("status").isTextual() || !result.path("reason").isTextual()
                || !result.path("criteria").isArray() || !result.path("unverified").isArray()
                || !(result.path("failureCode").isNull() || result.path("failureCode").isTextual())) throw invalidOutput();
        for (JsonNode text : result.path("unverified")) if (!text.isTextual()) throw invalidOutput();
        for (JsonNode criterion : result.path("criteria")) {
            requireExactFields(criterion, Set.of("code", "level", "reason", "evidence"));
            if (!criterion.path("code").isTextual() || !criterion.path("reason").isTextual()
                    || !(criterion.path("level").isNull() || criterion.path("level").isIntegralNumber())) throw invalidOutput();
            validateEvidenceJsonTypes(criterion.path("evidence"));
        }
    }
    private void validateEvidenceJsonTypes(JsonNode evidence) {
        if (!evidence.isArray()) throw invalidOutput();
        for (JsonNode item : evidence) {
            requireExactFields(item, Set.of("deliverableId", "sourceType", "kind", "quote", "observation", "location"));
            if (!item.path("deliverableId").isIntegralNumber() || !item.path("sourceType").isTextual()
                    || !item.path("kind").isTextual() || !isNullableString(item.path("quote"))
                    || !isNullableString(item.path("observation"))) throw invalidOutput();
            validateLocationJsonTypes(item.path("location"));
        }
    }

    private void validateLocationJsonTypes(JsonNode location) {
        if (location.isNull()) return;
        requireExactFields(location, Set.of("page", "section", "slide", "sheetName", "cellRange"));
        if (!(location.path("page").isNull() || location.path("page").isIntegralNumber())
                || !(location.path("slide").isNull() || location.path("slide").isIntegralNumber())
                || !isNullableString(location.path("section")) || !isNullableString(location.path("sheetName"))
                || !isNullableString(location.path("cellRange"))) throw invalidOutput();
    }

    private boolean isNullableString(JsonNode node) { return node.isNull() || node.isTextual(); }
    private void requireExactFields(JsonNode value, Set<String> expected) {
        if (value == null || !value.isObject() || value.size() != expected.size()) throw invalidOutput();
        for (String field : expected) if (!value.has(field)) throw invalidOutput();
    }

    private void validateEvidence(List<Evidence> evidence, Map<Long, EvaluationInput.Source> sourcesById) {
        if (evidence == null || evidence.size() > 30) throw invalidOutput();
        for (Evidence item : evidence) {
            if (item == null || item.deliverableId() == null || item.sourceType() == null
                    || item.kind() == null) throw invalidOutput();
            EvaluationInput.Source source = sourcesById.get(item.deliverableId());
            if (source == null || source.type() != item.sourceType()) throw invalidOutput();
            if (item.kind() == EvidenceKind.TEXT_QUOTE) {
                if (!isValidText(item.quote(), 4000) || item.observation() != null) throw invalidOutput();
                if (source.type() == SourceType.TEXT && (source.text() == null
                        || !normalizeLineEndings(source.text()).contains(normalizeLineEndings(item.quote())))) {
                    throw invalidOutput();
                }
            } else if (!isValidText(item.observation(), 4000) || item.quote() != null) throw invalidOutput();
            validateEvidenceLocation(item.location());
        }
    }

    private String normalizeLineEndings(String text) { return text.replace("\r\n", "\n").replace('\r', '\n'); }

    private void validateEvidenceLocation(Location location) {
        if (location == null) return;
        if ((location.page() != null && location.page() < 1)
                || (location.slide() != null && location.slide() < 1)
                || !isOptionalText(location.section(), 500) || !isOptionalText(location.sheetName(), 255)
                || !isOptionalText(location.cellRange(), 100)
                || (location.cellRange() != null && (location.sheetName() == null
                    || !location.cellRange().matches("[A-Z]{1,3}[1-9][0-9]*(?::[A-Z]{1,3}[1-9][0-9]*)?")))) throw invalidOutput();
    }

    private boolean isOptionalText(String text, int max) { return text == null || isValidText(text, max); }
    private boolean isValidText(String text, int max) { return text != null && !text.isBlank() && text.length() <= max; }
    private EvaluationFailure invalidOutput() { return new EvaluationFailure(FailureCode.OUTPUT_VALIDATION_FAILED); }
}
