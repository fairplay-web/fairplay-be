package com.fairplay.rag.service;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.rag.dto.RagQuestionResponse;
import com.fairplay.rag.dto.RagQuestionResponse.Reference;
import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.exception.RagException;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class RagAnswerValidator {
    private static final int MAX_ANSWER_CHARACTERS = 4000;
    private static final int MAX_REFERENCES = 5;
    private static final int MAX_ANSWER_PARTS = 5;
    // 응답 한계 최대5개 중 하나는 서버의 출처 생략 안내를 위해 확보한다.
    private static final int MAX_UNANSWERED_ITEMS = 4;
    private static final String PARTIAL_SOURCE_LIST =
            "답변에 사용한 본문의 출처가 일부 생략되어, 표시된 출처를 전체 자료 목록으로 볼 수 없습니다.";
    private static final int MAX_LIMITATION_CHARACTERS = 500;
    private static final int MAX_QUOTE_CHARACTERS = 300;
    private final JsonMapper jsonMapper;

    public RagAnswerValidator(JsonMapper jsonMapper) {
        this.jsonMapper =
                jsonMapper
                        .rebuild()
                        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                        .build();
    }

    public RagQuestionResponse validate(long teamId, String json, RagPrompt.Input input) {
        ModelAnswer answer = parseAnswer(json);
        validateAnswerRules(answer);
        var referencesByQuote = new LinkedHashMap<ModelReference, Reference>();
        var answerParts = new ArrayList<String>();
        for (AnswerPart part : answer.answers()) {
            answerParts.add(part.answer());
            for (Reference reference :
                    validateReferences(teamId, part.references(), input.sourcesById())) {
                referencesByQuote.putIfAbsent(
                        new ModelReference(reference.sourceId(), reference.quote()), reference);
            }
        }
        require(referencesByQuote.size() <= MAX_REFERENCES);
        if (answerParts.isEmpty()) return RagQuestionResponse.unavailable(teamId, "NO_EVIDENCE");
        String combinedAnswer = String.join("\n\n", answerParts);
        require(validText(combinedAnswer, MAX_ANSWER_CHARACTERS));
        List<Reference> references = List.copyOf(referencesByQuote.values());
        var limitations = new ArrayList<>(answer.unanswered());
        if (references.stream()
                        .anyMatch(
                                reference ->
                                        input.truncatedSourceIds().contains(reference.sourceId()))
                && !limitations.contains(PARTIAL_SOURCE_LIST)) {
            limitations.addFirst(PARTIAL_SOURCE_LIST);
        }
        return new RagQuestionResponse(
                teamId, true, null, combinedAnswer, references, List.copyOf(limitations));
    }

    private ModelAnswer parseAnswer(String json) {
        try {
            JsonNode tree = jsonMapper.readTree(json);
            validateJsonTypes(tree);
            return jsonMapper.treeToValue(tree, ModelAnswer.class);
        } catch (JacksonException failure) {
            throw RagException.invalidResponse(failure);
        }
    }

    private void validateJsonTypes(JsonNode tree) {
        require(
                tree != null
                        && tree.isObject()
                        && tree.path("answers").isArray()
                        && tree.path("unanswered").isArray());
        for (JsonNode part : tree.path("answers")) {
            require(
                    part.isObject()
                            && part.path("answer").isString()
                            && part.path("references").isArray());
            for (JsonNode reference : part.path("references"))
                require(
                        reference.isObject()
                                && reference.path("sourceId").isString()
                                && reference.path("quote").isString());
        }
        for (JsonNode unanswered : tree.path("unanswered")) require(unanswered.isString());
    }

    private void validateAnswerRules(ModelAnswer answer) {
        require(
                answer != null
                        && answer.answers() != null
                        && answer.answers().size() <= MAX_ANSWER_PARTS
                        && answer.unanswered() != null
                        && answer.unanswered().size() <= MAX_UNANSWERED_ITEMS);
        require(
                answer.unanswered().stream()
                        .allMatch(value -> validText(value, MAX_LIMITATION_CHARACTERS)));
        for (AnswerPart part : answer.answers())
            require(
                    part != null
                            && validText(part.answer(), MAX_ANSWER_CHARACTERS)
                            && part.references() != null
                            && !part.references().isEmpty()
                            && part.references().size() <= MAX_REFERENCES);
    }

    private List<Reference> validateReferences(
            long teamId, List<ModelReference> modelReferences, Map<String, RagSource> sourcesById) {
        var references = new ArrayList<Reference>();
        var seen = new HashSet<ModelReference>();
        for (ModelReference reference : modelReferences) {
            require(
                    reference != null
                            && reference.sourceId() != null
                            && validText(reference.quote(), MAX_QUOTE_CHARACTERS)
                            && seen.add(reference));
            RagSource source = sourcesById.get(reference.sourceId());
            require(source != null && source.content().contains(reference.quote()));
            references.add(toReference(teamId, reference, source));
        }
        return List.copyOf(references);
    }

    private Reference toReference(long teamId, ModelReference reference, RagSource source) {
        String sourceUrl =
                source.type() == DeliverableType.FILE
                        ? "/api/deliverables/" + source.deliverableId() + "/file"
                        : "/api/teams/" + teamId + "/deliverables";
        return new Reference(
                reference.sourceId(),
                source.deliverableId(),
                source.deliverableVersion(),
                source.title(),
                source.type(),
                sourceUrl,
                source.headingPath(),
                source.startLine(),
                source.endLine(),
                reference.quote(),
                source.pageNumber());
    }

    private boolean validText(String value, int maxCharacters) {
        return value != null && !value.isBlank() && value.length() <= maxCharacters;
    }

    private void require(boolean condition) {
        if (!condition) throw RagException.invalidResponse();
    }

    public record ModelReference(String sourceId, String quote) {}

    public record AnswerPart(String answer, List<ModelReference> references) {}

    public record ModelAnswer(List<AnswerPart> answers, List<String> unanswered) {}
}
