package com.fairplay.rag.dto;

import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.entity.RagDocumentIndex.Status;

import java.util.List;

public record RagIndexStatusResponse(
        long teamId,
        boolean enabled,
        long readyCount,
        long preparingCount,
        long failedCount,
        long unsupportedCount,
        int page,
        int size,
        long totalElements,
        List<Item> items) {
    public record Item(
            long deliverableId,
            long deliverableVersion,
            String title,
            Status status,
            FailureCode failureCode) {}
}
