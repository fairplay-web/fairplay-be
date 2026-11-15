package com.fairplay.team.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.team.dto.request.UpdateTeamApplicationRequest;
import com.fairplay.team.dto.response.TeamApplicationResponse;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamApplicationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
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
@RequestMapping("/api")
@RequiredArgsConstructor
public class TeamApplicationController {

    private final TeamApplicationService teamApplicationService;

    @GetMapping("/teams/{teamId}/applications")
    public ResponseEntity<List<TeamApplicationResponse>> getApplications(
            Principal principal, @Positive @PathVariable Long teamId,
            @RequestParam(defaultValue = "PENDING") TeamMembershipStatus status
    ) {
        return ResponseEntity.ok(teamApplicationService.getApplications(CurrentUser.id(principal), teamId, status));
    }

    @PostMapping("/teams/{teamId}/applications")
    public ResponseEntity<Void> apply(
            Principal principal,
            @Positive @PathVariable Long teamId
    ) {
        teamApplicationService.apply(CurrentUser.id(principal), teamId);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/team-applications/{applicationId}")
    public ResponseEntity<Void> decide(
            Principal principal,
            @Positive @PathVariable Long applicationId,
            @Valid @RequestBody UpdateTeamApplicationRequest request
    ) {
        teamApplicationService.decideApplication(CurrentUser.id(principal), applicationId, request.status());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/teams/{teamId}/applications/me")
    public ResponseEntity<Void> cancel(Principal principal, @Positive @PathVariable Long teamId) {
        teamApplicationService.cancelApplication(CurrentUser.id(principal), teamId);
        return ResponseEntity.noContent().build();
    }

}
