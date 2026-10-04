package com.fairplay.deliverable.dto;

import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.entity.DeliverableType;
import java.time.OffsetDateTime;
import java.util.UUID;

public record DeliverableResponse(Long id, Long teamId, Long taskId, UUID authorId, String title,
        String description, DeliverableCategory category, DeliverableType type, String textOrUrl,
        Long version, OffsetDateTime createdAt, OffsetDateTime updatedAt, FileMetadata file) {
    public record FileMetadata(String originalFilename, String contentType, Long sizeBytes, String sha256, String downloadPath) {}
    public static DeliverableResponse from(Deliverable deliverable) {
        FileMetadata file = deliverable.getType() == DeliverableType.FILE ? new FileMetadata(deliverable.getOriginalFilename(),
                deliverable.getContentType(), deliverable.getSizeBytes(), deliverable.getSha256(), "/api/deliverables/" + deliverable.getId() + "/file") : null;
        return new DeliverableResponse(deliverable.getId(), deliverable.getTeamId(), deliverable.getTaskId(), deliverable.getAuthorId(), deliverable.getTitle(),
                deliverable.getDescription(), deliverable.getCategory(), deliverable.getType(), deliverable.getTextOrUrl(), deliverable.getVersion(),
                deliverable.getCreatedAt(), deliverable.getUpdatedAt(), file);
    }
}
