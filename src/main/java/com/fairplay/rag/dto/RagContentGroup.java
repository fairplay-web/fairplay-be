package com.fairplay.rag.dto;

import java.util.List;

public record RagContentGroup(String content, List<RagSource> sources, long totalSourceCount) {
    public RagContentGroup {
        sources = List.copyOf(sources);
    }
}
