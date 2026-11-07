package com.fairplay.rag.dto;

import com.fairplay.deliverable.entity.DeliverableType;

public record RagSourceResponse(
        long teamId,
        long deliverableId,
        long deliverableVersion,
        String title,
        DeliverableType type,
        String content,
        Integer pageNumber) {}
