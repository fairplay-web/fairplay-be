package com.fairplay.space.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.space.dto.request.CreateSpaceJoinCodeRequest;
import com.fairplay.space.dto.request.CreateSpaceRequest;
import com.fairplay.space.dto.request.JoinSpaceRequest;
import com.fairplay.space.dto.request.UpdateTeamBuildingPeriodRequest;
import com.fairplay.space.dto.response.SpaceResponse;
import com.fairplay.space.dto.response.SpaceDetailResponse;
import com.fairplay.space.dto.response.MySpaceSummaryResponse;
import com.fairplay.space.dto.response.SpaceJoinCodeResponse;
import com.fairplay.space.dto.response.SpaceMembershipResponse;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceJoinCode;
import com.fairplay.space.service.SpaceService;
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
@RequestMapping("/api/spaces")
@RequiredArgsConstructor
public class SpaceController {

    private final SpaceService spaceService;

    @PostMapping
    public ResponseEntity<SpaceResponse> createSpace(
            Principal principal,
            @Valid @RequestBody CreateSpaceRequest request
    ) {
        Space space = spaceService.createSpace(
                CurrentUser.id(principal),
                request.name(),
                request.description(),
                request.startAt(),
                request.endAt(),
                request.teamBuildingOpensAt(),
                request.teamBuildingClosesAt()
        );

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(spaceService.toResponse(space));
    }

    @PostMapping("/join")
    public ResponseEntity<SpaceMembershipResponse> joinSpace(
            Principal principal,
            @Valid @RequestBody JoinSpaceRequest request
    ) {
        return ResponseEntity.ok(SpaceMembershipResponse.from(
                spaceService.joinSpace(CurrentUser.id(principal), request.code())));
    }

    @PostMapping("/{spaceId}/join-code")
    public ResponseEntity<SpaceJoinCodeResponse> createJoinCode(
            Principal principal,
            @Positive @PathVariable Long spaceId,
            @Valid @RequestBody CreateSpaceJoinCodeRequest request
    ) {
        SpaceJoinCode joinCode = spaceService.createJoinCode(
                CurrentUser.id(principal),
                spaceId,
                request.expirationMinutes()
        );

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(SpaceJoinCodeResponse.from(joinCode));
    }

    @PostMapping("/{spaceId}/join-code/rotate")
    public ResponseEntity<SpaceJoinCodeResponse> rotateJoinCode(
            Principal principal,
            @Positive @PathVariable Long spaceId,
            @Valid @RequestBody CreateSpaceJoinCodeRequest request
    ) {
        SpaceJoinCode joinCode = spaceService.rotateJoinCode(
                CurrentUser.id(principal),
                spaceId,
                request.expirationMinutes()
        );

        return ResponseEntity.ok(SpaceJoinCodeResponse.from(joinCode));
    }

    @GetMapping("/{spaceId}/join-code")
    public ResponseEntity<SpaceJoinCodeResponse> getJoinCode(
            Principal principal,
            @Positive @PathVariable Long spaceId
    ) {
        SpaceJoinCode joinCode = spaceService.getActiveJoinCode(CurrentUser.id(principal), spaceId);

        return ResponseEntity.ok(SpaceJoinCodeResponse.from(joinCode));
    }

    @PostMapping("/{spaceId}/join-code/revoke")
    public ResponseEntity<Void> revokeJoinCode(
            Principal principal,
            @Positive @PathVariable Long spaceId
    ) {
        spaceService.revokeJoinCode(CurrentUser.id(principal), spaceId);

        return ResponseEntity.noContent().build();
    }

    @GetMapping
    public ResponseEntity<List<MySpaceSummaryResponse>> getMySpaces(
            Principal principal
    ) {
        return ResponseEntity.ok(spaceService.getMySpaces(CurrentUser.id(principal)));
    }

    @GetMapping("/{spaceId}")
    public ResponseEntity<SpaceDetailResponse> getSpace(
            Principal principal, @Positive @PathVariable Long spaceId
    ) {
        return ResponseEntity.ok(spaceService.getSpace(CurrentUser.id(principal), spaceId));
    }

    @PatchMapping("/{spaceId}/team-building-period")
    public ResponseEntity<SpaceResponse> updateTeamBuildingPeriod(
            Principal principal, @Positive @PathVariable Long spaceId,
            @Valid @RequestBody UpdateTeamBuildingPeriodRequest request
    ) {
        return ResponseEntity.ok(spaceService.updateTeamBuildingPeriod(CurrentUser.id(principal), spaceId,
                request.teamBuildingOpensAt(), request.teamBuildingClosesAt(), request.expectedVersion()));
    }
}
