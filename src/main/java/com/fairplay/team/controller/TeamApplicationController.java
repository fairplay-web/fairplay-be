package com.fairplay.team.controller;

import com.fairplay.team.dto.request.UpdateTeamApplicationRequest;
import com.fairplay.team.dto.response.TeamApplicationResponse;
import com.fairplay.team.service.TeamService;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TeamApplicationController {

    private final TeamService teamService;

    @PostMapping("/teams/{teamId}/applications")
    public ResponseEntity<TeamApplicationResponse> apply(
            Principal principal,
            @PathVariable Long teamId
    ) {
        TeamApplicationResponse response = TeamApplicationResponse.from(
                teamService.apply(currentUserId(principal), teamId)
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PatchMapping("/team-applications/{applicationId}")
    public ResponseEntity<TeamApplicationResponse> decide(
            Principal principal,
            @PathVariable Long applicationId,
            @Valid @RequestBody UpdateTeamApplicationRequest request
    ) {
        TeamApplicationResponse response = TeamApplicationResponse.from(
                teamService.decideApplication(currentUserId(principal), applicationId, request.status())
        );

        return ResponseEntity.ok(response);
    }

    private UUID currentUserId(Principal principal) {
        return UUID.fromString(principal.getName());
    }
}
