package com.fairplay.deliverable.storage;
public record PreparedFile(String fileKey, String originalFilename, String contentType, Long sizeBytes, String sha256) {}
