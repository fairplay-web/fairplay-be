package com.fairplay.rag.service;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.rag.dto.RagContentGroup;
import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.exception.RagException;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class RagPrompt {
    private static final int MAX_CONTEXT_BYTES = 32 * 1024;
    private static final int MAX_BODY_CHARACTERS = 5000;
    private static final int MAX_SOURCES = 20;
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

    public Input prepare(String question, List<RagContentGroup> candidates) {
        var selected = new ArrayList<>(candidates);
        while (!selected.isEmpty()) {
            List<List<RagSource>> locations =
                    selected.stream()
                            .<List<RagSource>>map(
                                    group -> new ArrayList<>(List.of(group.sources().getFirst())))
                            .toList();
            Input input = buildInput(question, selected, locations);
            if (selected.stream().mapToInt(group -> group.content().length()).sum()
                            <= MAX_BODY_CHARACTERS
                    && fitsContext(input)) {
                return addSourceLocations(question, selected, locations, input);
            }
            selected.removeLast();
        }
        throw RagException.contextTooLarge();
    }

    private Input addSourceLocations(
            String question,
            List<RagContentGroup> groups,
            List<List<RagSource>> locations,
            Input input) {
        var representatives = new ArrayList<List<RagSource>>();
        var repeatedLocations = new ArrayList<List<RagSource>>();
        for (RagContentGroup group : groups) {
            var documentIds = new HashSet<Long>();
            documentIds.add(group.sources().getFirst().deliverableId());
            var otherDocuments = new ArrayList<RagSource>();
            var sameDocuments = new ArrayList<RagSource>();
            for (RagSource source : group.sources().subList(1, group.sources().size())) {
                if (documentIds.add(source.deliverableId())) otherDocuments.add(source);
                else sameDocuments.add(source);
            }
            representatives.add(otherDocuments);
            repeatedLocations.add(sameDocuments);
        }
        input = addLocations(question, groups, locations, representatives, input);
        return addLocations(question, groups, locations, repeatedLocations, input);
    }

    private Input addLocations(
            String question,
            List<RagContentGroup> groups,
            List<List<RagSource>> locations,
            List<List<RagSource>> candidates,
            Input input) {
        int largestSourceList = candidates.stream().mapToInt(List::size).max().orElse(0);
        for (int sourceIndex = 0; sourceIndex < largestSourceList; sourceIndex++) {
            for (int groupIndex = 0; groupIndex < groups.size(); groupIndex++) {
                if (input.sourcesById().size() == MAX_SOURCES) return input;
                if (sourceIndex >= candidates.get(groupIndex).size()) continue;
                List<RagSource> groupLocations = locations.get(groupIndex);
                groupLocations.add(candidates.get(groupIndex).get(sourceIndex));
                Input expanded = buildInput(question, groups, locations);
                if (fitsContext(expanded)) input = expanded;
                else groupLocations.removeLast();
            }
        }
        return input;
    }

    private Input buildInput(
            String question,
            List<RagContentGroup> groups,
            List<List<RagSource>> locations) {
        var bodiesById = new LinkedHashMap<String, ModelGroup>();
        var metadataById = new LinkedHashMap<String, ModelSource>();
        var sourcesById = new LinkedHashMap<String, RagSource>();
        var truncatedSourceIds = new HashSet<String>();
        for (int groupIndex = 0; groupIndex < groups.size(); groupIndex++) {
            String groupId = "G" + (groupIndex + 1);
            RagContentGroup group = groups.get(groupIndex);
            boolean sourcesTruncated =
                    locations.get(groupIndex).size() < group.totalSourceCount();
            bodiesById.put(
                    groupId,
                    new ModelGroup(group.content(), sourcesTruncated));
            for (RagSource source : locations.get(groupIndex)) {
                String sourceId = "S" + (sourcesById.size() + 1);
                sourcesById.put(sourceId, source);
                if (sourcesTruncated) truncatedSourceIds.add(sourceId);
                metadataById.put(
                        sourceId,
                        new ModelSource(
                                groupId,
                                source.deliverableId(),
                                source.deliverableVersion(),
                                source.title(),
                                source.type(),
                                source.headingPath(),
                                source.startLine(),
                                source.endLine(),
                                source.pageNumber()));
            }
        }
        String body =
                jsonMapper.writeValueAsString(
                        Map.of("question", question, "groups", bodiesById, "sources", metadataById));
        return new Input(body, sourcesById, truncatedSourceIds);
    }

    private boolean fitsContext(Input input) {
        return jsonMapper.writeValueAsBytes(
                                List.of(
                                        Map.of("role", "system", "content", instructions),
                                        Map.of("role", "user", "content", input.body())))
                        .length
                <= MAX_CONTEXT_BYTES;
    }

    private record ModelGroup(String content, boolean sourcesTruncated) {}

    private record ModelSource(
            String groupId,
            long deliverableId,
            long deliverableVersion,
            String title,
            DeliverableType type,
            List<String> headingPath,
            int startLine,
            int endLine,
            Integer pageNumber) {}

    public record Input(
            String body, Map<String, RagSource> sourcesById, Set<String> truncatedSourceIds) {
        public Input {
            sourcesById = Collections.unmodifiableMap(new LinkedHashMap<>(sourcesById));
            truncatedSourceIds = Set.copyOf(truncatedSourceIds);
        }
    }
}
