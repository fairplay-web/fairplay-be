package com.fairplay.ai.service;

import com.fairplay.ai.client.ReviewFailure;
import com.fairplay.ai.client.ReviewInput;
import com.fairplay.ai.config.AiReviewProperties;
import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import com.fairplay.ai.exception.AiReviewException;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.task.entity.Task;
import com.fairplay.task.repository.TaskRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ReviewInputService {
    private final DeliverableRepository deliverableRepository;
    private final TaskRepository taskRepository;
    private final LocalFileStore localFileStore;
    private final AiReviewProperties aiReviewProperties;

    public void validateSubmission(Long taskId) {
        List<Deliverable> materials = deliverableRepository.findByTaskIdOrderByIdAsc(taskId);
        if (materials.isEmpty()) throw AiReviewException.inputRequired();
        if (materials.size() > aiReviewProperties.getMaxDeliverables()) throw AiReviewException.inputTooLarge();
        long totalBytes = 0;
        for (Deliverable material : materials) {
            if (material.getType() == DeliverableType.TEXT) totalBytes += material.getText().getBytes(StandardCharsets.UTF_8).length;
            else {
                if (!aiReviewProperties.getSupportedExtensions().contains(extension(material))) throw AiReviewException.unsupportedFormat();
                totalBytes += material.getSizeBytes();
            }
            if (totalBytes > aiReviewProperties.getMaxInputBytes()) throw AiReviewException.inputTooLarge();
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReviewInput load(Long taskId) {
        Task task = taskRepository.findById(taskId).orElseThrow(() -> new ReviewFailure(FailureCode.REVIEW_NOT_EXECUTABLE));
        List<Deliverable> materials = deliverableRepository.findByTaskIdOrderByIdAsc(taskId);
        if (materials.isEmpty()) throw new ReviewFailure(FailureCode.REVIEW_INPUT_CHANGED);
        List<ReviewInput.Source> sources = new ArrayList<>();
        long totalBytes = 0;
        for (Deliverable material : materials) {
            ReviewInput.Source source = material.getType() == DeliverableType.TEXT
                    ? new ReviewInput.Source(material.getId(), material.getTitle(), material.getVersion(),
                        DeliverableType.TEXT, material.getText(), null, null, null)
                    : readFile(material);
            totalBytes += source.type() == DeliverableType.TEXT ? source.text().getBytes(StandardCharsets.UTF_8).length : source.bytes().length;
            if (sources.size() >= aiReviewProperties.getMaxDeliverables() || totalBytes > aiReviewProperties.getMaxInputBytes()) {
                throw new ReviewFailure(FailureCode.REVIEW_INPUT_CHANGED);
            }
            sources.add(source);
        }
        return new ReviewInput(task.getTitle(), task.getDescription(), List.copyOf(sources));
    }

    private ReviewInput.Source readFile(Deliverable material) {
        if (!aiReviewProperties.getSupportedExtensions().contains(extension(material))) {
            throw new ReviewFailure(FailureCode.UNSUPPORTED_REVIEW_FORMAT, material.getId());
        }
        try (var stream = localFileStore.open(material.getFileKey())) {
            byte[] bytes = stream.readNBytes(10485761);
            if (bytes.length != material.getSizeBytes()) throw new ReviewFailure(FailureCode.DOCUMENT_UNREADABLE, material.getId());
            return new ReviewInput.Source(material.getId(), material.getTitle(), material.getVersion(), DeliverableType.FILE, null,
                    "deliverable-" + material.getId() + "." + extension(material), material.getContentType(), bytes);
        } catch (IOException | ApiException failure) {
            throw new ReviewFailure(FailureCode.DOCUMENT_UNREADABLE, material.getId(), failure);
        }
    }

    private String extension(Deliverable material) {
        String filename = material.getOriginalFilename();
        return filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }
}
