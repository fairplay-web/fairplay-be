package com.fairplay.briefing.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.briefing.dto.TeamBriefingResponse;
import com.fairplay.briefing.service.TeamBriefingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/teams/{teamId}/briefing")
public class TeamBriefingController {
    private final TeamBriefingService teamBriefingService;

    public record AcknowledgeRequest(@NotNull UUID ackToken, @Size(min = 1, max = 80) String itemId) {}

    @GetMapping
    public TeamBriefingResponse getBriefing(
            Principal principal, @Positive @PathVariable long teamId) {
        return teamBriefingService.getBriefing(CurrentUser.id(principal), teamId);
    }

    @PostMapping("/acknowledge")
    public ResponseEntity<Void> acknowledge(
            Principal principal,
            @Positive @PathVariable long teamId,
            @Valid @RequestBody AcknowledgeRequest request) {
        teamBriefingService.acknowledge(CurrentUser.id(principal), teamId, request.ackToken(), request.itemId());
        return ResponseEntity.noContent().build();
    }
}
