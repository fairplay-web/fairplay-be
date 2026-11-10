package com.fairplay.rag.dto;

import com.fairplay.deliverable.entity.DeliverableType;

import java.util.List;

public record RagSource(
        long deliverableId,
        long deliverableVersion,
        String title,
        DeliverableType type,
        String content,
        List<String> headingPath,
        int startLine,
        int endLine,
        Integer pageNumber) {}
