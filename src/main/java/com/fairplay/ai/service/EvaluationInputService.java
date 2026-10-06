package com.fairplay.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.client.EvaluationInput;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.dto.AiEvaluationResponse.SourceType;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.entity.Task;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class EvaluationInputService {
    private final DeliverableRepository deliverables;
    private final LocalFileStore files;
    private final ObjectMapper mapper;
    private final AiEvaluationProperties properties;
    private final JdbcTemplate jdbc;

    public record Policy(String model, String promptVersion, String rubricVersion, Set<String> extensions, long maxBytes) {}
    public Policy policy(Long spaceId) {
        List<Policy> pinned = jdbc.query("SELECT * FROM space_ai_policies WHERE space_id=?", (row, index) ->
                new Policy(row.getString("model"), row.getString("prompt_version"), row.getString("rubric_version"),
                    extensions(row.getString("supported_extensions")), row.getLong("max_input_bytes")), spaceId);
        return pinned.isEmpty() ? new Policy(properties.model(), AiEvaluationProperties.PROMPT_VERSION,
                AiEvaluationProperties.RUBRIC_VERSION, properties.supportedExtensions(), properties.maxInputBytes()) : pinned.get(0);
    }
    public static Set<String> extensions(String value) {
        return value == null || value.isBlank() ? Set.of() : Set.of(value.split(","));
    }

    public CompletionBlockReason completionBlock(Task task, Long spaceId) {
        if (!properties.enabled()) return null;
        try { metadata(task, policy(spaceId)); return null; }
        catch (EvaluationFailure failure) {
            return switch (failure.code()) {
                case EVALUATION_INPUT_INSUFFICIENT -> CompletionBlockReason.EVALUATION_DELIVERABLE_REQUIRED;
                case INPUT_LIMIT_EXCEEDED -> CompletionBlockReason.EVALUATION_INPUT_LIMIT_EXCEEDED;
                default -> CompletionBlockReason.EVALUATION_INPUT_INVALID;
            };
        }
    }

    public EvaluationInput load(Task task, Policy policy) {
        return buildInput(task, policy, true);
    }
    public EvaluationInput metadata(Task task, Policy policy) {
        return buildInput(task, policy, false);
    }
    private EvaluationInput buildInput(Task task, Policy policy, boolean readOriginalBytes) {
        List<Deliverable> included = deliverables.findByTaskIdOrderByIdAsc(task.getId()).stream()
                .filter(deliverable -> deliverable.getType() == DeliverableType.TEXT
                    || (deliverable.getType() == DeliverableType.FILE
                        && AiEvaluationProperties.TARGET_EXTENSIONS.contains(extension(deliverable.getOriginalFilename())))).toList();
        if (included.isEmpty()) throw new EvaluationFailure(FailureCode.EVALUATION_INPUT_INSUFFICIENT);
        if (included.size() > 10) throw new EvaluationFailure(FailureCode.INPUT_LIMIT_EXCEEDED);
        List<EvaluationInput.Source> sources = new ArrayList<>();
        long total = bytes(task.getTitle()).length + bytes(task.getDescription()).length;
        for (Deliverable deliverable : included) {
            if (deliverable.getType() == DeliverableType.TEXT) {
                String text = deliverable.getTextOrUrl();
                if (text == null || text.isBlank()) throw new EvaluationFailure(FailureCode.EVALUATION_INPUT_INSUFFICIENT);
                total += bytes(text).length;
                if (total > policy.maxBytes()) throw new EvaluationFailure(FailureCode.INPUT_LIMIT_EXCEEDED);
                sources.add(new EvaluationInput.Source(deliverable.getId(), deliverable.getVersion(), SourceType.TEXT,
                        text, null, null, null, sha256(bytes(text))));
            } else {
                if (!policy.extensions().contains(extension(deliverable.getOriginalFilename()))) {
                    throw new EvaluationFailure(FailureCode.INPUT_FORMAT_UNSUPPORTED);
                }
                if (deliverable.getSizeBytes() == null || deliverable.getSizeBytes() < 1) {
                    throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE);
                }
                total += deliverable.getSizeBytes();
                if (total > policy.maxBytes()) throw new EvaluationFailure(FailureCode.INPUT_LIMIT_EXCEEDED);
                byte[] original = null;
                try (var stream = files.open(deliverable.getFileKey())) {
                    if (readOriginalBytes) original = stream.readNBytes(10485761);
                } catch (IOException | RuntimeException failure) { throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE); }
                if (readOriginalBytes && (original.length != deliverable.getSizeBytes() || !sha256(original).equals(deliverable.getSha256()))) {
                    throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE);
                }
                sources.add(new EvaluationInput.Source(deliverable.getId(), deliverable.getVersion(), SourceType.FILE,
                        null, "deliverable-" + deliverable.getId() + "." + extension(deliverable.getOriginalFilename()),
                        deliverable.getContentType(), original, deliverable.getSha256()));
            }
        }
        try {
            var manifest = new LinkedHashMap<String, Object>();
            manifest.put("title", task.getTitle()); manifest.put("description", task.getDescription());
            manifest.put("sources", manifest(sources));
            return new EvaluationInput(task.getTitle(), task.getDescription(), List.copyOf(sources),
                    sha256(mapper.writeValueAsBytes(manifest)));
        } catch (IOException failure) { throw new IllegalStateException("평가 입력 hash 생성 실패", failure); }
    }
    // Only IDs, versions and hashes are persisted; original content is never copied.
    public List<Map<String, Object>> manifest(List<EvaluationInput.Source> sources) {
        return sources.stream().map(source -> Map.<String, Object>of("id", source.id(), "version", source.version(),
                "type", source.type(), "sha256", source.sha256())).toList();
    }
    private String extension(String name) {
        if (name == null) return "";
        return name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }
    private byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private String sha256(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
