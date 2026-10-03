package com.fairplay.team.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.team.dto.request.AssignDeputyRequest;
import com.fairplay.team.dto.request.CreateTeamRequest;
import com.fairplay.team.dto.response.TeamResponse;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.dto.response.TeamMemberResponse;
import com.fairplay.team.service.TeamService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.List;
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

    @GetMapping("/teams/{teamId}")
    public ResponseEntity<TeamDetailResponse> getTeam(
            Principal principal, @Positive @PathVariable Long teamId
    ) {
        return ResponseEntity.ok(teamService.getTeamDetail(CurrentUser.id(principal), teamId));
    }

    @GetMapping("/teams/{teamId}/members")
    public ResponseEntity<List<TeamMemberResponse>> getMembers(
            Principal principal, @Positive @PathVariable Long teamId
    ) {
        return ResponseEntity.ok(teamService.getMembers(CurrentUser.id(principal), teamId));
    }

    @GetMapping("/spaces/{spaceId}/teams")
    public ResponseEntity<List<TeamResponse>> getTeams(
            Principal principal,
            @Positive @PathVariable Long spaceId
    ) {
        List<TeamResponse> response = teamService.getTeams(CurrentUser.id(principal), spaceId)
                .stream()
                .map(TeamResponse::from)
                .toList();

        return ResponseEntity.ok(response);
    }

    @PostMapping("/spaces/{spaceId}/teams")
    public ResponseEntity<TeamResponse> createTeam(
            Principal principal,
            @Positive @PathVariable Long spaceId,
            @Valid @RequestBody CreateTeamRequest request
    ) {
        TeamResponse response = TeamResponse.from(
                teamService.createTeam(CurrentUser.id(principal), spaceId, request.name())
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PatchMapping("/teams/{teamId}/deputy")
    public ResponseEntity<TeamResponse> assignDeputy(
            Principal principal,
            @Positive @PathVariable Long teamId,
            @Valid @RequestBody AssignDeputyRequest request
    ) {
        TeamResponse response = TeamResponse.from(
                teamService.assignDeputy(CurrentUser.id(principal), teamId, request.userId())
        );

        return ResponseEntity.ok(response);
    }
}
