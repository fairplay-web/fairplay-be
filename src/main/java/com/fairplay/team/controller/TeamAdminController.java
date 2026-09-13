package com.fairplay.team.controller;

import com.fairplay.team.dto.request.AssignDeputyRequest;
import com.fairplay.team.dto.response.TeamResponse;
import com.fairplay.team.service.TeamService;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/teams")
@RequiredArgsConstructor
public class TeamAdminController {

    private final TeamService teamService;

    @PatchMapping("/{teamId}/deputy")
    public ResponseEntity<TeamResponse> assignDeputy(
            Principal principal,
            @PathVariable Long teamId,
            @Valid @RequestBody AssignDeputyRequest request
    ) {
        TeamResponse response = TeamResponse.from(
                teamService.assignDeputy(currentUserId(principal), teamId, request.userId())
        );

        return ResponseEntity.ok(response);
    }

    private UUID currentUserId(Principal principal) {
        return UUID.fromString(principal.getName());
    }
}
