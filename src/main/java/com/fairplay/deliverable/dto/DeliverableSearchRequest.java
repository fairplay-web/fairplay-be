package com.fairplay.deliverable.dto;

import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.entity.DeliverableType;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.data.domain.Sort;

public record DeliverableSearchRequest(@Size(max = 100) String q, DeliverableType type,
        DeliverableCategory category, UUID authorId, Boolean unlinkedOnly, Order sort) {
    public enum Order { CREATED_DESC, UPDATED_DESC, TITLE_ASC }

    public static DeliverableSearchRequest defaults() {
        return new DeliverableSearchRequest(null, null, null, null, false, null);
    }

    public boolean isUnlinkedOnly() { return Boolean.TRUE.equals(unlinkedOnly); }

    public Sort sortOrder() {
        Sort primary = switch (sort == null ? Order.CREATED_DESC : sort) {
            case CREATED_DESC -> Sort.by(Sort.Direction.DESC, "createdAt");
            case UPDATED_DESC -> Sort.by(Sort.Direction.DESC, "updatedAt");
            case TITLE_ASC -> Sort.by(Sort.Direction.ASC, "title");
        };
        return primary.and(Sort.by(Sort.Direction.DESC, "id"));
    }
}
