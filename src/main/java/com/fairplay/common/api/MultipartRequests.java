package com.fairplay.common.api;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Set;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

public final class MultipartRequests {
    private MultipartRequests() { }

    public static void requireSingleFileWithMetadata(HttpServletRequest request) {
        Set<String> allowedParts = Set.of("metadata", "file");
        try {
            var parts = request.getParts();
            var multipart = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
            if (multipart == null || multipart.getFiles("file").size() != 1) throw ApiException.invalidRequest();
            if (parts.stream().anyMatch(part -> !allowedParts.contains(part.getName()))
                    || multipart.getMultiFileMap().keySet().stream().anyMatch(part -> !allowedParts.contains(part))
                    || request.getParameterMap().keySet().stream().anyMatch(part -> !allowedParts.contains(part))) {
                throw ApiException.invalidRequest();
            }
            long metadataCount = Math.max(parts.stream().filter(part -> part.getName().equals("metadata")).count(),
                    multipart.getFiles("metadata").size());
            if (metadataCount != 1) throw ApiException.invalidRequest();
        } catch (IOException | ServletException exception) {
            throw ApiException.invalidRequest();
        }
    }
}
