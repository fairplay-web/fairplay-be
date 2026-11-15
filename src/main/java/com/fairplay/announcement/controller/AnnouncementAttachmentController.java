package com.fairplay.announcement.controller;

import com.fairplay.announcement.dto.request.UploadAnnouncementAttachmentRequest;
import com.fairplay.announcement.dto.response.AnnouncementResponse;
import com.fairplay.announcement.service.AnnouncementAttachmentService;
import com.fairplay.auth.security.CurrentUser;
import com.fairplay.common.api.MultipartRequests;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/spaces/{spaceId}/announcements/{announcementId}/attachments")
@RequiredArgsConstructor
public class AnnouncementAttachmentController {
    private final AnnouncementAttachmentService announcementAttachmentService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AnnouncementResponse> upload(Principal principal,
            @Positive @PathVariable Long spaceId, @Positive @PathVariable Long announcementId,
            @Valid @RequestPart("metadata") UploadAnnouncementAttachmentRequest metadata,
            @RequestPart("file") MultipartFile file, HttpServletRequest request) {
        MultipartRequests.requireSingleFileWithMetadata(request);
        return ResponseEntity.status(201).body(announcementAttachmentService.upload(CurrentUser.id(principal), spaceId,
                announcementId, metadata.expectedVersion(), file));
    }

    @GetMapping("/{attachmentId}/file")
    public ResponseEntity<InputStreamResource> download(Principal principal,
            @Positive @PathVariable Long spaceId, @Positive @PathVariable Long announcementId,
            @Positive @PathVariable Long attachmentId) {
        var file = announcementAttachmentService.download(CurrentUser.id(principal), spaceId, announcementId, attachmentId);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.contentType())).contentLength(file.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(new InputStreamResource(file.stream()));
    }

    @DeleteMapping("/{attachmentId}")
    public ResponseEntity<Void> delete(Principal principal, @Positive @PathVariable Long spaceId,
            @Positive @PathVariable Long announcementId, @Positive @PathVariable Long attachmentId,
            @PositiveOrZero @RequestParam Long expectedVersion) {
        announcementAttachmentService.delete(CurrentUser.id(principal), spaceId, announcementId, attachmentId, expectedVersion);
        return ResponseEntity.noContent().build();
    }
}
