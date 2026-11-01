package com.fairplay.ai.client;

import com.fairplay.deliverable.entity.DeliverableType;
import java.util.List;

public record ReviewInput(String title, String description, List<Source> sources) {
    public record Source(Long id, String title, Long version, DeliverableType type, String text, String filename, String contentType, byte[] bytes) {}
}
