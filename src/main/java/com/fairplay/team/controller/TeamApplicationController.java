package com.fairplay.team.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.common.api.ApiException;
import com.fairplay.team.dto.request.UpdateTeamApplicationRequest;
import com.fairplay.team.dto.response.TeamApplicationResponse;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.io.IOException;
import java.security.Principal;
import java.util.List;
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
@RequestMapping("/api")
@RequiredArgsConstructor
public class TeamApplicationController {

    private final TeamService teamService;

    @GetMapping("/teams/{teamId}/applications")
    public ResponseEntity<List<TeamApplicationResponse>> getApplications(
            Principal principal, @Positive @PathVariable Long teamId,
            @RequestParam(defaultValue = "PENDING") TeamMembershipStatus status
    ) {
        return ResponseEntity.ok(teamService.getApplications(CurrentUser.id(principal), teamId, status));
    }

    @PostMapping("/teams/{teamId}/applications")
    public ResponseEntity<TeamApplicationResponse> apply(
            Principal principal,
            @Positive @PathVariable Long teamId
    ) {
        TeamApplicationResponse response = teamService.applicationResponse(CurrentUser.id(principal),
                teamService.apply(CurrentUser.id(principal), teamId)
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PatchMapping("/team-applications/{applicationId}")
    public ResponseEntity<TeamApplicationResponse> decide(
            Principal principal,
            @Positive @PathVariable Long applicationId,
            @Valid @RequestBody UpdateTeamApplicationRequest request
    ) {
        TeamApplicationResponse response = teamService.applicationResponse(CurrentUser.id(principal),
                teamService.decideApplication(CurrentUser.id(principal), applicationId, request.status())
        );

        return ResponseEntity.ok(response);
    }

    @DeleteMapping("/teams/{teamId}/applications/me")
    public ResponseEntity<Void> cancel(Principal principal, @Positive @PathVariable Long teamId,
                                       HttpServletRequest request) {
        requireEmptyInput(request);
        teamService.cancelApplication(CurrentUser.id(principal), teamId);
        return ResponseEntity.noContent().build();
    }

    private void requireEmptyInput(HttpServletRequest request) {
        try {
            if (request.getQueryString() != null || request.getContentLengthLong() > 0
                    || !request.getParameterMap().isEmpty() || request.getInputStream().read() != -1) {
                throw ApiException.invalidRequest();
            }
        } catch (IOException failure) {
            throw ApiException.invalidRequest();
        }
    }
}
