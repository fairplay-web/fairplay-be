package com.fairplay.announcement.controller;

import com.fairplay.announcement.dto.request.CreateAnnouncementRequest;
import com.fairplay.announcement.dto.request.UpdateAnnouncementRequest;
import com.fairplay.announcement.dto.response.AnnouncementResponse;
import com.fairplay.announcement.dto.response.AnnouncementPageResponse;
import com.fairplay.announcement.service.AnnouncementService;
import com.fairplay.auth.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.net.URI;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/spaces/{spaceId}/announcements")
@RequiredArgsConstructor
public class AnnouncementController {
    private final AnnouncementService announcementService;

    @GetMapping
    public AnnouncementPageResponse list(Principal principal, @Positive @PathVariable Long spaceId,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Min(1) @Max(100) @RequestParam(defaultValue = "20") int size) {
        return announcementService.list(CurrentUser.id(principal), spaceId, page, size);
    }

    @PostMapping
    public ResponseEntity<AnnouncementResponse> create(Principal principal, @Positive @PathVariable Long spaceId,
            @Valid @RequestBody CreateAnnouncementRequest request) {
        AnnouncementResponse created = announcementService.create(CurrentUser.id(principal), spaceId, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/spaces/" + spaceId + "/announcements/" + created.id()))
                .body(created);
    }

    @GetMapping("/{announcementId}")
    public AnnouncementResponse get(Principal principal, @Positive @PathVariable Long spaceId,
            @Positive @PathVariable Long announcementId) {
        return announcementService.get(CurrentUser.id(principal), spaceId, announcementId);
    }

    @PatchMapping("/{announcementId}")
    public AnnouncementResponse update(Principal principal, @Positive @PathVariable Long spaceId,
            @Positive @PathVariable Long announcementId, @Valid @RequestBody UpdateAnnouncementRequest request) {
        return announcementService.update(CurrentUser.id(principal), spaceId, announcementId, request);
    }

    @DeleteMapping("/{announcementId}")
    public ResponseEntity<Void> delete(Principal principal, @Positive @PathVariable Long spaceId,
            @Positive @PathVariable Long announcementId, @PositiveOrZero @RequestParam Long expectedVersion) {
        announcementService.delete(CurrentUser.id(principal), spaceId, announcementId, expectedVersion);
        return ResponseEntity.noContent().build();
    }
}
