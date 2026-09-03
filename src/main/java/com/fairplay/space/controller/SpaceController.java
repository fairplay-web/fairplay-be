package com.fairplay.space.controller;

import com.fairplay.space.dto.request.CreateSpaceJoinCodeRequest;
import com.fairplay.space.dto.request.CreateSpaceRequest;
import com.fairplay.space.dto.request.JoinSpaceRequest;
import com.fairplay.space.dto.response.CreateSpaceResponse;
import com.fairplay.space.dto.response.SpaceJoinCodeResponse;
import com.fairplay.space.dto.response.SpaceMembershipResponse;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceJoinCode;
import com.fairplay.space.service.SpaceService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/spaces")
@RequiredArgsConstructor
public class SpaceController {

    private final SpaceService spaceService;

    @PostMapping
    public ResponseEntity<CreateSpaceResponse> createSpace(
            @RequestHeader("X-USER-ID") Long managerId,
            @Valid @RequestBody CreateSpaceRequest request
    ) {
        Space space = spaceService.createSpace(
                managerId,
                request.name(),
                request.description(),
                request.startAt(),
                request.endAt(),
                request.status()
        );

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(CreateSpaceResponse.from(space));
    }

    @PostMapping("/join")
    public ResponseEntity<Void> joinSpace(
            @RequestHeader("X-USER-ID") Long userId,
            @Valid @RequestBody JoinSpaceRequest request
    ) {
        spaceService.joinSpace(userId, request.code());

        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{spaceId}/join-code")
    public ResponseEntity<SpaceJoinCodeResponse> createJoinCode(
            @RequestHeader("X-USER-ID") Long managerId,
            @PathVariable Long spaceId,
            @Valid @RequestBody CreateSpaceJoinCodeRequest request
    ) {
        SpaceJoinCode joinCode = spaceService.createJoinCode(
                managerId,
                spaceId,
                request.expirationMinutes()
        );

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(SpaceJoinCodeResponse.from(joinCode));
    }

    @PostMapping("/{spaceId}/join-code/rotate")
    public ResponseEntity<SpaceJoinCodeResponse> rotateJoinCode(
            @RequestHeader("X-USER-ID") Long managerId,
            @PathVariable Long spaceId,
            @Valid @RequestBody CreateSpaceJoinCodeRequest request
    ) {
        SpaceJoinCode joinCode = spaceService.rotateJoinCode(
                managerId,
                spaceId,
                request.expirationMinutes()
        );

        return ResponseEntity.ok(SpaceJoinCodeResponse.from(joinCode));
    }

    @GetMapping
    public ResponseEntity<List<SpaceMembershipResponse>> getMySpaces(
            @RequestHeader("X-USER-ID") Long userId
    ) {
        List<SpaceMembershipResponse> response = spaceService.getMySpaceMemberships(userId)
                .stream()
                .map(SpaceMembershipResponse::from)
                .toList();

        return ResponseEntity.ok(response);
    }
}
