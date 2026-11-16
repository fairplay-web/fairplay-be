package com.fairplay.deliverable.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.DeliverableSearchRequest;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.common.api.MultipartRequests;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.deliverable.service.DeliverableQueryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class DeliverableController {
    private final DeliverableCommandService deliverableCommandService;
    private final DeliverableQueryService deliverableQueryService;

    @GetMapping("/teams/{teamId}/deliverables")
    public List<DeliverableResponse> getDeliverables(Principal principal, @Positive @PathVariable Long teamId,
            @Positive @RequestParam(required = false) Long taskId,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Min(1) @Max(100) @RequestParam(defaultValue = "20") int size,
            @Valid @ModelAttribute DeliverableSearchRequest search) {
        return deliverableQueryService.getDeliverables(CurrentUser.id(principal), teamId, taskId, page, size, search);
    }

    @PostMapping("/teams/{teamId}/deliverables")
    public ResponseEntity<DeliverableResponse> createTextDeliverable(Principal principal, @Positive @PathVariable Long teamId,
            @Valid @RequestBody CreateDeliverableRequest request) {
        return ResponseEntity.status(201).body(deliverableCommandService.createTextDeliverable(CurrentUser.id(principal), teamId, request));
    }

    @PostMapping(value = "/teams/{teamId}/deliverables/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DeliverableResponse> createFileDeliverable(Principal principal, @Positive @PathVariable Long teamId,
            @Valid @RequestPart("metadata") UploadDeliverableRequest metadata, @RequestPart MultipartFile file, HttpServletRequest servletRequest) {
        validateMultipartParts(servletRequest);
        return ResponseEntity.status(201).body(deliverableCommandService.createFileDeliverable(CurrentUser.id(principal), teamId, metadata, file));
    }

    @PatchMapping(value = "/deliverables/{deliverableId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public DeliverableResponse update(Principal principal, @Positive @PathVariable Long deliverableId,
            @Valid @RequestBody UpdateDeliverableRequest request) {
        return deliverableCommandService.update(CurrentUser.id(principal), deliverableId, request, null);
    }

    @PatchMapping(value = "/deliverables/{deliverableId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public DeliverableResponse replaceDeliverableFile(Principal principal, @Positive @PathVariable Long deliverableId,
            @Valid @RequestPart UpdateDeliverableRequest metadata, @RequestPart MultipartFile file, HttpServletRequest servletRequest) {
        validateMultipartParts(servletRequest);
        return deliverableCommandService.update(CurrentUser.id(principal), deliverableId, metadata, file);
    }

    @DeleteMapping("/deliverables/{deliverableId}")
    public ResponseEntity<Void> delete(Principal principal, @Positive @PathVariable Long deliverableId,
            @PositiveOrZero @RequestParam Long expectedVersion) {
        deliverableCommandService.delete(CurrentUser.id(principal), deliverableId, expectedVersion);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/deliverables/{deliverableId}")
    public DeliverableResponse getDeliverable(Principal principal, @Positive @PathVariable Long deliverableId,
            @PositiveOrZero @RequestParam(required = false) Long expectedVersion) {
        return deliverableQueryService.getDeliverable(CurrentUser.id(principal), deliverableId, expectedVersion);
    }

    @GetMapping("/deliverables/{deliverableId}/file")
    public ResponseEntity<InputStreamResource> downloadDeliverableFile(Principal principal, @Positive @PathVariable Long deliverableId,
            @PositiveOrZero @RequestParam(required = false) Long expectedVersion) {
        var download = deliverableQueryService.downloadDeliverableFile(CurrentUser.id(principal), deliverableId, expectedVersion);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(download.contentType())).contentLength(download.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(download.filename(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(new InputStreamResource(download.stream()));
    }

    private void validateMultipartParts(HttpServletRequest request) {
        MultipartRequests.requireSingleFileWithMetadata(request);
    }
}
