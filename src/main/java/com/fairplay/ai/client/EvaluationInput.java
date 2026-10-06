package com.fairplay.ai.client;

import com.fairplay.ai.dto.AiEvaluationResponse.SourceType;
import java.util.List;

public record EvaluationInput(String title, String description, List<Source> sources, String hash) {
    public record Source(Long id, Long version, SourceType type, String text, String filename,
                         String contentType, byte[] originalBytes, String sha256) {}
}
