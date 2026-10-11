package com.fairplay.ai.service;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class EvaluationInputService {
    private static final int MAX_DELIVERABLE_COUNT = 10;
    private static final int MAX_FILE_READ_BYTES = 10 * 1024 * 1024 + 1;

    private final DeliverableRepository deliverableRepository;
    private final LocalFileStore localFileStore;
    private final AiEvaluationProperties properties;

    public record Policy(String model, Set<String> extensions, long maxBytes) {}
    public Policy policy() {
        return new Policy(properties.model(), properties.supportedExtensions(), properties.maxInputBytes());
    }
    public static Set<String> extensions(String value) {
        return value == null || value.isBlank() ? Set.of() : Set.of(value.split(","));
    }

    public CompletionBlockReason completionBlock(Task task) {
        if (!properties.enabled()) return null;
        try {
            metadata(task, policy());
            return null;
        } catch (EvaluationFailure failure) {
            return completionBlockReason(failure.code());
        }
    }

    public static CompletionBlockReason completionBlockReason(FailureCode failureCode) {
        return switch (failureCode) {
            case EVALUATION_INPUT_INSUFFICIENT -> CompletionBlockReason.EVALUATION_DELIVERABLE_REQUIRED;
            case INPUT_LIMIT_EXCEEDED -> CompletionBlockReason.EVALUATION_INPUT_LIMIT_EXCEEDED;
            default -> CompletionBlockReason.EVALUATION_INPUT_INVALID;
        };
    }

    public EvaluationInput load(Task task, Policy policy) {
        return buildInput(task, policy, true);
    }
    public EvaluationInput metadata(Task task, Policy policy) {
        return buildInput(task, policy, false);
    }

    private EvaluationInput buildInput(Task task, Policy policy, boolean readOriginalBytes) {
        List<Deliverable> includedDeliverables = deliverableRepository.findByTaskIdOrderByIdAsc(task.getId());
        if (includedDeliverables.isEmpty()) throw new EvaluationFailure(FailureCode.EVALUATION_INPUT_INSUFFICIENT);
        if (includedDeliverables.size() > MAX_DELIVERABLE_COUNT) throw new EvaluationFailure(FailureCode.INPUT_LIMIT_EXCEEDED);
        List<EvaluationInput.Source> sources = new ArrayList<>();
        long totalInputBytes = utf8Bytes(task.getTitle()).length + utf8Bytes(task.getDescription()).length;
        for (Deliverable deliverable : includedDeliverables) {
            if (deliverable.getType() == DeliverableType.TEXT) {
                String text = deliverable.getText();
                if (text == null || text.isBlank()) throw new EvaluationFailure(FailureCode.EVALUATION_INPUT_INSUFFICIENT);
                totalInputBytes += utf8Bytes(text).length;
                requireWithinInputLimit(totalInputBytes, policy);
                sources.add(new EvaluationInput.Source(deliverable.getId(), SourceType.TEXT,
                        text, null, null, null));
            } else {
                validateFileMetadata(deliverable, policy);
                totalInputBytes += deliverable.getSizeBytes();
                requireWithinInputLimit(totalInputBytes, policy);
                sources.add(buildFileSource(deliverable, readOriginalBytes));
            }
        }
        return new EvaluationInput(task.getTitle(), task.getDescription(), List.copyOf(sources));
    }

    private void validateFileMetadata(Deliverable deliverable, Policy policy) {
        if (!policy.extensions().contains(fileExtension(deliverable.getOriginalFilename()))) {
            throw new EvaluationFailure(FailureCode.INPUT_FORMAT_UNSUPPORTED);
        }
        if (deliverable.getSizeBytes() == null || deliverable.getSizeBytes() < 1) {
            throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE);
        }
    }

    private void requireWithinInputLimit(long totalInputBytes, Policy policy) {
        if (totalInputBytes > policy.maxBytes()) throw new EvaluationFailure(FailureCode.INPUT_LIMIT_EXCEEDED);
    }

    private EvaluationInput.Source buildFileSource(Deliverable deliverable, boolean readOriginalBytes) {
        byte[] originalBytes = null;
        try (var stream = localFileStore.open(deliverable.getFileKey())) {
            if (readOriginalBytes) originalBytes = stream.readNBytes(MAX_FILE_READ_BYTES);
        } catch (IOException | RuntimeException fileReadFailure) {
            throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE);
        }
        if (readOriginalBytes && originalBytes.length != deliverable.getSizeBytes()) {
            throw new EvaluationFailure(FailureCode.DOCUMENT_UNREADABLE);
        }
        return new EvaluationInput.Source(deliverable.getId(), SourceType.FILE,
                null, "deliverable-" + deliverable.getId() + "." + fileExtension(deliverable.getOriginalFilename()),
                deliverable.getContentType(), originalBytes);
    }

    private String fileExtension(String filename) {
        if (filename == null) return "";
        return filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    private byte[] utf8Bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
}
