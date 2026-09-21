package com.fairplay.team.controller;

import com.fairplay.team.dto.request.AssignDeputyRequest;
import com.fairplay.team.dto.request.CreateTeamRequest;
import com.fairplay.team.dto.response.TeamResponse;
import com.fairplay.team.service.TeamService;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TeamController {

    private final TeamService teamService;

    @GetMapping("/spaces/{spaceId}/teams")
    public ResponseEntity<List<TeamResponse>> getTeams(
            Principal principal,
            @PathVariable Long spaceId
    ) {
        List<TeamResponse> response = teamService.getTeams(currentUserId(principal), spaceId)
                .stream()
                .map(TeamResponse::from)
                .toList();

        return ResponseEntity.ok(response);
    }

    @PostMapping("/spaces/{spaceId}/teams")
    public ResponseEntity<TeamResponse> createTeam(
            Principal principal,
            @PathVariable Long spaceId,
            @Valid @RequestBody CreateTeamRequest request
    ) {
        TeamResponse response = TeamResponse.from(
                teamService.createTeam(currentUserId(principal), spaceId, request.name())
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PatchMapping("/teams/{teamId}/deputy")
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
