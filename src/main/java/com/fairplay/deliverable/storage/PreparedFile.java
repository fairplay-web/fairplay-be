package com.fairplay.deliverable.storage;
public record PreparedFile(String key, String originalFilename, String contentType, Long sizeBytes, String sha256) {}
