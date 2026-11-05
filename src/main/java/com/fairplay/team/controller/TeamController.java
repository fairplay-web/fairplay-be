package com.fairplay.team.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.team.dto.request.CreateTeamRequest;
import com.fairplay.team.dto.request.TeamDeletionConsentRequest;
import com.fairplay.team.dto.request.TeamLeaveRequest;
import com.fairplay.team.dto.response.TeamDeletionRequestResponse;
import com.fairplay.team.dto.response.TeamLeavePreviewResponse;
import com.fairplay.team.dto.response.TeamResponse;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.dto.response.TeamMemberResponse;
import com.fairplay.team.dto.response.MyWorkSummaryResponse;
import com.fairplay.team.service.MyWorkSummaryService;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamLeaveService;
import com.fairplay.team.service.TeamService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TeamController {

    private final TeamService teamService;
    private final TeamDeletionService teamDeletionService;
    private final TeamLeaveService teamLeaveService;
    private final MyWorkSummaryService myWorkSummaryService;

    @GetMapping("/teams/{teamId}/my-work-summary")
    public ResponseEntity<MyWorkSummaryResponse> getMyWorkSummary(
            Principal principal, @Positive @PathVariable Long teamId
    ) {
        return ResponseEntity.ok(myWorkSummaryService.getMyWorkSummary(CurrentUser.id(principal), teamId));
    }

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
    public ResponseEntity<TeamDetailResponse> createTeam(
            Principal principal,
            @Positive @PathVariable Long spaceId,
            @Valid @RequestBody CreateTeamRequest request
    ) {
        TeamDetailResponse response = teamService.createTeam(CurrentUser.id(principal), spaceId, request.name());

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/teams/{teamId}/deletion-requests")
    public ResponseEntity<TeamDeletionRequestResponse> createDeletionRequest(
            Principal principal, @Positive @PathVariable Long teamId
    ) {
        TeamDeletionService.DeletionRequestCreation result = teamDeletionService.createDeletionRequest(CurrentUser.id(principal), teamId);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.response());
    }

    @GetMapping("/teams/{teamId}/deletion-request")
    public ResponseEntity<TeamDeletionRequestResponse> getDeletionRequest(
            Principal principal, @Positive @PathVariable Long teamId
    ) {
        return ResponseEntity.ok(teamDeletionService.getDeletionRequest(CurrentUser.id(principal), teamId));
    }

    @PutMapping("/team-deletion-requests/{requestId}/consent")
    public ResponseEntity<TeamDeletionRequestResponse> updateDeletionConsent(
            Principal principal, @Positive @PathVariable Long requestId,
            @Valid @RequestBody TeamDeletionConsentRequest request
    ) {
        return ResponseEntity.ok(teamDeletionService.updateDeletionConsent(CurrentUser.id(principal), requestId, request.agree()));
    }

    @DeleteMapping("/teams/{teamId}")
    public ResponseEntity<Void> deleteTeam(
            Principal principal, @Positive @PathVariable Long teamId,
            @Positive @RequestParam Long deletionRequestId,
            @RequestParam @PositiveOrZero Long expectedVersion
    ) {
        teamDeletionService.deleteTeam(CurrentUser.id(principal), teamId, deletionRequestId, expectedVersion);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/teams/{teamId}/members/me/leave-preview")
    public TeamLeavePreviewResponse previewLeave(Principal principal, @Positive @PathVariable Long teamId) {
        return teamLeaveService.preview(CurrentUser.id(principal), teamId);
    }

    @PostMapping("/teams/{teamId}/members/me/leave")
    public ResponseEntity<Void> leaveWithHandoffs(Principal principal, @Positive @PathVariable Long teamId,
                                                @Valid @RequestBody TeamLeaveRequest request) {
        teamLeaveService.leaveWithHandoffs(CurrentUser.id(principal), teamId, request);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/teams/{teamId}/members/me")
    public ResponseEntity<Void> leaveTeam(
            Principal principal, @Positive @PathVariable Long teamId,
            @RequestParam(required = false) UUID nextLeaderId,
            @RequestParam(required = false) UUID handoffToUserId
    ) {
        teamLeaveService.leaveTeam(CurrentUser.id(principal), teamId, nextLeaderId, handoffToUserId);
        return ResponseEntity.noContent().build();
    }

}
