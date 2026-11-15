package com.fairplay.rag.service;

import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.dto.RagContentGroup;
import com.fairplay.rag.exception.RagException;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.JacksonException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class RagReranker {
    public static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_CANDIDATES = 40;
    private static final int MAX_RESULTS = 5;
    private static final int MAX_INPUT_BYTES = 64 * 1024;
    private static final int MAX_ESTIMATED_TOKENS = 12_000;
    private final JsonMapper jsonMapper;
    private final OpenAiRagClient openAiRagClient;
    // Model-specific billing tokens may differ; this is a local input budget estimate.
    private static final Encoding TOKEN_ENCODING = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.O200K_BASE);
    private final String instructions;
    private final String schema;

    public RagReranker(JsonMapper jsonMapper, OpenAiRagClient openAiRagClient) {
        this.jsonMapper = jsonMapper;
        this.openAiRagClient = openAiRagClient;
        instructions = readResource("rag/rerank-instructions.txt");
        schema = readResource("rag/rerank-schema.json");
    }

    private String readResource(String path) {
        try (var resource = new ClassPathResource(path).getInputStream()) {
            return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("재순위화 지침과 형식을 읽지 못했습니다.", failure);
        }
    }

    public Input prepare(String question, List<RagContentGroup> candidates) {
        if (candidates.isEmpty() || candidates.size() > MAX_CANDIDATES)
            throw RagException.invalidResponse();
        var selected = new LinkedHashMap<String, RagContentGroup>();
        // Repository order alternates the best remaining ranks from both retrieval routes.
        // Fit whole groups; never cut original text or detach its document provenance.
        for (RagContentGroup group : candidates) {
            String id = "G" + (selected.size() + 1);
            selected.put(id, group);
            String body = body(question, selected);
            String payload = instructions + "\n" + schema + "\n" + body;
            if (payload.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES
                    || TOKEN_ENCODING.countTokensOrdinary(payload) > MAX_ESTIMATED_TOKENS) {
                selected.remove(id);
            }
        }
        if (selected.isEmpty()) throw RagException.contextTooLarge();
        return new Input(body(question, selected), selected);
    }

    private String body(String question, Map<String, RagContentGroup> groups) {
        var bodies = new LinkedHashMap<String, Object>();
        groups.forEach((id, group) -> bodies.put(id, Map.of(
                "content", group.content(),
                "sources", group.sources().stream().map(source -> Map.of(
                        "title", source.title(), "headingPath", source.headingPath())).toList())));
        return jsonMapper.writeValueAsString(Map.of(
                "question", question, "requestedCount", Math.min(MAX_RESULTS, groups.size()),
                "groups", bodies));
    }

    public List<RagContentGroup> rank(Input input, Duration timeout) {
        String raw = openAiRagClient.rerank(instructions, schema, input.body(), timeout);
        if (raw == null || raw.isBlank()) throw RagException.invalidResponse();
        try {
            var result = jsonMapper.readTree(raw);
            if (!result.isObject() || result.size() != 1) throw RagException.invalidResponse();
            var ids = result.path("groupIds");
            int expectedCount = Math.min(MAX_RESULTS, input.groups().size());
            if (!ids.isArray() || ids.size() != expectedCount) throw RagException.invalidResponse();
            var selected = new ArrayList<RagContentGroup>();
            var seen = new HashSet<String>();
            for (var id : ids) {
                if (!id.isString() || !seen.add(id.asString())) throw RagException.invalidResponse();
                var group = input.groups().get(id.asString());
                if (group == null) throw RagException.invalidResponse();
                selected.add(group);
            }
            return List.copyOf(selected);
        } catch (JacksonException failure) {
            throw RagException.invalidResponse();
        }
    }

    public record Input(String body, Map<String, RagContentGroup> groups) {
        public Input {
            groups = Collections.unmodifiableMap(new LinkedHashMap<>(groups));
        }
    }
}
