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
    public static DeliverableResponse from(Deliverable d) {
        FileMetadata file = d.getType() == DeliverableType.FILE ? new FileMetadata(d.getOriginalFilename(),
                d.getContentType(), d.getSizeBytes(), d.getSha256(), "/api/deliverables/" + d.getId() + "/file") : null;
        return new DeliverableResponse(d.getId(), d.getTeamId(), d.getTaskId(), d.getAuthorId(), d.getTitle(),
                d.getDescription(), d.getCategory(), d.getType(), d.getTextOrUrl(), d.getVersion(),
                d.getCreatedAt(), d.getUpdatedAt(), file);
    }
}
