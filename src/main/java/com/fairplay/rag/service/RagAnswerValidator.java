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
        var parts = new ArrayList<RagQuestionResponse.Part>();
        boolean truncated = false;
        int length = 0;
        for (AnswerPart part : answer.answers()) {
            length += part.answer().length() + (parts.isEmpty() ? 0 : 2);
            var ids = new ArrayList<String>();
            validateReferences(part.references(), input.sourcesById());
            for (ModelReference reference : part.references()) {
                RagSource source = input.sourcesById().get(reference.sourceId());
                truncated |= input.truncatedSourceIds().contains(reference.sourceId());
                Reference validated = referencesByQuote.computeIfAbsent(reference,
                        key -> toReference(teamId, key, source, "ref-" + (referencesByQuote.size() + 1)));
                ids.add(validated.id());
            }
            parts.add(new RagQuestionResponse.Part(part.answer(), List.copyOf(ids)));
        }
        require(length <= MAX_ANSWER_CHARACTERS && referencesByQuote.size() <= MAX_REFERENCES);
        if (parts.isEmpty()) return RagQuestionResponse.unavailable(teamId, "NO_EVIDENCE");
        var limitations = new ArrayList<>(answer.unanswered());
        if (truncated && !limitations.contains(PARTIAL_SOURCE_LIST)) limitations.addFirst(PARTIAL_SOURCE_LIST);
        return new RagQuestionResponse(teamId, true, null, null, List.copyOf(parts),
                List.copyOf(referencesByQuote.values()), List.copyOf(limitations));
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

    private void validateReferences(
            List<ModelReference> modelReferences, Map<String, RagSource> sourcesById) {
        var seen = new HashSet<ModelReference>();
        for (ModelReference reference : modelReferences) {
            require(
                    reference != null
                            && reference.sourceId() != null
                            && validText(reference.quote(), MAX_QUOTE_CHARACTERS)
                            && seen.add(reference));
            RagSource source = sourcesById.get(reference.sourceId());
            require(source != null && source.content().contains(reference.quote()));
        }
    }

    private Reference toReference(long teamId, ModelReference reference, RagSource source, String id) {
        String sourceUrl = "/api/teams/" + teamId + "/rag/sources/" + source.deliverableId()
                + "?expectedVersion=" + source.deliverableVersion();
        if (source.pageNumber() != null) sourceUrl += "&pageNumber=" + source.pageNumber();
        String originalUrl = source.type() == DeliverableType.FILE
                ? "/api/deliverables/" + source.deliverableId() + "/file?expectedVersion=" + source.deliverableVersion() : null;
        return new Reference(id, source.deliverableId(), source.deliverableVersion(), source.title(), source.type(),
                source.type() == DeliverableType.TEXT ? "TEXT" : null, sourceUrl, originalUrl,
                source.headingPath(), source.startLine(), source.endLine(), source.pageNumber(), reference.quote());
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
