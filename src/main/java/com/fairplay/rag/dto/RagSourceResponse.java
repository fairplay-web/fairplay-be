package com.fairplay.rag.dto;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.entity.Deliverable;

public record RagSourceResponse(
        long teamId,
        long deliverableId,
        long deliverableVersion,
        String title,
        DeliverableType type,
        String content,
        Integer pageNumber) {
    public static RagSourceResponse from(long teamId, long deliverableId, long expectedVersion,
            Deliverable source, String content, Integer pageNumber) {
        return new RagSourceResponse(teamId, deliverableId, expectedVersion, source.getTitle(), source.getType(),
                content, pageNumber);
    }
}
