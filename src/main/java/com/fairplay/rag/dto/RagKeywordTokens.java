package com.fairplay.rag.dto;

import java.util.List;

public record RagKeywordTokens(List<String> body, List<String> context) {
    public RagKeywordTokens {
        body = List.copyOf(body);
        context = List.copyOf(context);
    }
}
