package com.fairplay.deliverable.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.service.DeliverableService;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.Set;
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
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class DeliverableController {
    private final DeliverableService deliverableService;

    @GetMapping("/teams/{teamId}/deliverables")
    public List<DeliverableResponse> list(Principal principal, @Positive @PathVariable Long teamId,
            @Positive @RequestParam(required = false) Long taskId,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Min(1) @Max(100) @RequestParam(defaultValue = "20") int size) {
        return deliverableService.list(CurrentUser.id(principal), teamId, taskId, page, size);
    }

    @PostMapping("/teams/{teamId}/deliverables")
    public ResponseEntity<DeliverableResponse> create(Principal principal, @Positive @PathVariable Long teamId,
            @Valid @RequestBody CreateDeliverableRequest request) {
        return ResponseEntity.status(201).body(deliverableService.create(CurrentUser.id(principal), teamId, request));
    }

    @PostMapping(value = "/teams/{teamId}/deliverables/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DeliverableResponse> upload(Principal principal, @Positive @PathVariable Long teamId,
            @Valid @ModelAttribute UploadDeliverableRequest request, @RequestPart MultipartFile file, HttpServletRequest servletRequest) {
        validateMultipartParts(servletRequest, false);
        return ResponseEntity.status(201).body(deliverableService.upload(CurrentUser.id(principal), teamId, request, file));
    }

    @PatchMapping(value = "/deliverables/{deliverableId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public DeliverableResponse update(Principal principal, @Positive @PathVariable Long deliverableId,
            @Valid @RequestBody UpdateDeliverableRequest request) {
        return deliverableService.update(CurrentUser.id(principal), deliverableId, request, null);
    }

    @PatchMapping(value = "/deliverables/{deliverableId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public DeliverableResponse replaceDeliverableFile(Principal principal, @Positive @PathVariable Long deliverableId,
            @Valid @RequestPart UpdateDeliverableRequest metadata, @RequestPart MultipartFile file, HttpServletRequest servletRequest) {
        validateMultipartParts(servletRequest, true);
        return deliverableService.update(CurrentUser.id(principal), deliverableId, metadata, file);
    }

    @DeleteMapping("/deliverables/{deliverableId}")
    public ResponseEntity<Void> delete(Principal principal, @Positive @PathVariable Long deliverableId,
            @PositiveOrZero @RequestParam Long expectedVersion) {
        deliverableService.delete(CurrentUser.id(principal), deliverableId, expectedVersion);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/deliverables/{deliverableId}/file")
    public ResponseEntity<InputStreamResource> download(Principal principal, @Positive @PathVariable Long deliverableId) {
        var file = deliverableService.download(CurrentUser.id(principal), deliverableId);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.contentType())).contentLength(file.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(new InputStreamResource(file.stream()));
    }

    private void validateMultipartParts(HttpServletRequest request, boolean isFileReplacement) {
        Set<String> allowedPartNames = isFileReplacement ? Set.of("metadata", "file") : Set.of("taskId", "title", "description", "category", "file");
        try {
            var parts = request.getParts();
            var multipartRequest = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
            if (multipartRequest == null) throw DeliverableException.invalidRequest();
            if (parts.stream().anyMatch(part -> !allowedPartNames.contains(part.getName()))
                    || multipartRequest.getFiles("file").size() != 1
                    || multipartRequest.getMultiFileMap().keySet().stream().anyMatch(partName -> !allowedPartNames.contains(partName))
                    || (isFileReplacement && Math.max(parts.stream().filter(part -> part.getName().equals("metadata")).count(),
                        multipartRequest.getFiles("metadata").size()) != 1)
                    || request.getParameterMap().keySet().stream().anyMatch(partName -> !allowedPartNames.contains(partName))) {
                throw DeliverableException.invalidRequest();
            }
        } catch (IOException | ServletException exception) { throw DeliverableException.invalidRequest(); }
    }
}
