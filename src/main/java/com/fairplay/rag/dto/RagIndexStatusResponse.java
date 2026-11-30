package com.fairplay.rag.dto;

import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.entity.RagDocumentIndex.Status;
import com.fairplay.rag.repository.RagChunkRepository.IndexStatusItem;
import com.fairplay.rag.repository.RagChunkRepository.IndexStatusSummary;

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
    public static RagIndexStatusResponse from(long teamId, boolean enabled, int page, int size, IndexStatusSummary summary) {
        return new RagIndexStatusResponse(teamId, enabled, summary.readyCount(), summary.preparingCount(),
                summary.failedCount(), summary.unsupportedCount(), page, size,
                summary.readyCount() + summary.preparingCount() + summary.failedCount() + summary.unsupportedCount(),
                summary.items().stream().map(Item::from).toList());
    }

    public record Item(
            long deliverableId,
            long deliverableVersion,
            String title,
            Status status,
            FailureCode failureCode) {
        public static Item from(IndexStatusItem item) {
            return new Item(item.deliverableId(), item.sourceVersion(), item.title(), item.status(), item.failureCode());
        }
    }
}
