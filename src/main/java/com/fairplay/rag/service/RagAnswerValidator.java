package com.fairplay.rag.service;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.rag.dto.RagQuestionResponse;
import com.fairplay.rag.dto.RagQuestionResponse.Reference;
import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.exception.RagException;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

@Component
public class RagAnswerValidator {
    private static final int MAX_ANSWER_CHARACTERS = 4000;
    private static final int MAX_REFERENCES = 5;
    private static final int MAX_LIMITATIONS = 5;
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

    public RagQuestionResponse validate(long teamId, String json, List<RagSource> sources) {
        ModelAnswer answer;
        try {
            var tree = jsonMapper.readTree(json);
            require(
                    tree != null
                            && tree.isObject()
                            && tree.path("answerable").isBoolean()
                            && tree.path("answer").isString()
                            && tree.path("references").isArray()
                            && tree.path("limitations").isArray());
            for (var reference : tree.path("references"))
                require(
                        reference.isObject()
                                && reference.path("sourceId").isString()
                                && reference.path("quote").isString());
            for (var limitation : tree.path("limitations")) require(limitation.isString());
            answer = jsonMapper.treeToValue(tree, ModelAnswer.class);
        } catch (JacksonException failure) {
            throw RagException.of("RAG_INVALID_RESPONSE", failure);
        }
        require(
                answer != null
                        && answer.answerable() != null
                        && validText(answer.answer(), MAX_ANSWER_CHARACTERS)
                        && answer.references() != null
                        && answer.references().size() <= MAX_REFERENCES
                        && answer.limitations() != null
                        && answer.limitations().size() <= MAX_LIMITATIONS);
        require(answer.answerable() != answer.references().isEmpty());
        require(
                answer.limitations().stream()
                        .allMatch(value -> validText(value, MAX_LIMITATION_CHARACTERS)));
        if (!answer.answerable()) {
            require(
                    answer.answer().equals(RagQuestionResponse.NO_EVIDENCE)
                            && answer.limitations().isEmpty());
            return RagQuestionResponse.unavailable(teamId, "NO_EVIDENCE");
        }
        List<Reference> references = new ArrayList<>();
        var seen = new HashSet<ModelReference>();
        for (ModelReference reference : answer.references()) {
            require(
                    reference != null
                            && reference.sourceId() != null
                            && validText(reference.quote(), MAX_QUOTE_CHARACTERS)
                            && seen.add(reference));
            int sourceIndex = -1;
            for (int index = 0; index < sources.size(); index++)
                if (reference.sourceId().equals("S" + (index + 1))) sourceIndex = index;
            require(sourceIndex >= 0);
            RagSource source = sources.get(sourceIndex);
            require(source.content().contains(reference.quote()));
            String url =
                    source.type() == DeliverableType.FILE
                            ? "/api/deliverables/" + source.deliverableId() + "/file"
                            : "/api/teams/" + teamId + "/deliverables";
            references.add(
                    new Reference(
                            reference.sourceId(),
                            source.deliverableId(),
                            source.deliverableVersion(),
                            source.title(),
                            source.type(),
                            url,
                            source.headingPath(),
                            source.startLine(),
                            source.endLine(),
                            reference.quote()));
        }
        return new RagQuestionResponse(
                teamId,
                true,
                null,
                answer.answer(),
                List.copyOf(references),
                List.copyOf(answer.limitations()));
    }

    private boolean validText(String value, int maxCharacters) {
        return value != null && !value.isBlank() && value.length() <= maxCharacters;
    }

    private void require(boolean condition) {
        if (!condition) throw RagException.of("RAG_INVALID_RESPONSE");
    }

    public record ModelReference(String sourceId, String quote) {}

    public record ModelAnswer(
            Boolean answerable,
            String answer,
            List<ModelReference> references,
            List<String> limitations) {}
}
