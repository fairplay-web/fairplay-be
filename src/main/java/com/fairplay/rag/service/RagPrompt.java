package com.fairplay.rag.service;

import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.exception.RagException;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class RagPrompt {
    private static final int MAX_CONTEXT_BYTES = 32 * 1024;
    private static final int MAX_SOURCE_CHARACTERS = 5000;
    private final JsonMapper jsonMapper;
    private final String instructions;
    private final String schema;

    public RagPrompt(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
        try (var prompt = new ClassPathResource("rag/answer-instructions.txt").getInputStream();
                var format = new ClassPathResource("rag/answer-schema.json").getInputStream()) {
            instructions = new String(prompt.readAllBytes(), StandardCharsets.UTF_8);
            schema = new String(format.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("RAG 안내와 응답 형식을 읽지 못했습니다.", failure);
        }
    }

    public String instructions() {
        return instructions;
    }

    public String schema() {
        return schema;
    }

    public Input prepare(String question, List<RagSource> candidates) {
        var selected = new ArrayList<>(candidates);
        while (!selected.isEmpty()) {
            var sourcesById = new LinkedHashMap<String, RagSource>();
            for (int index = 0; index < selected.size(); index++)
                sourcesById.put("S" + (index + 1), selected.get(index));
            String body =
                    jsonMapper.writeValueAsString(
                            Map.of("question", question, "sources", sourcesById));
            int contextBytes =
                    jsonMapper.writeValueAsBytes(
                                    List.of(
                                            Map.of("role", "system", "content", instructions),
                                            Map.of("role", "user", "content", body)))
                            .length;
            if (contextBytes <= MAX_CONTEXT_BYTES
                    && selected.stream().mapToInt(source -> source.content().length()).sum()
                            <= MAX_SOURCE_CHARACTERS) return new Input(body, sourcesById);
            selected.removeLast();
        }
        throw RagException.contextTooLarge();
    }

    public record Input(String body, Map<String, RagSource> sourcesById) {
        public Input {
            sourcesById = Collections.unmodifiableMap(new LinkedHashMap<>(sourcesById));
        }
    }
}
