package com.fairplay.space.controller;

import com.fairplay.space.dto.request.CreateSpaceRequest;
import com.fairplay.space.dto.request.JoinSpaceRequest;
import com.fairplay.space.dto.response.CreateSpaceResponse;
import com.fairplay.space.dto.response.SpaceMembershipResponse;
import com.fairplay.space.entity.Space;
import com.fairplay.space.service.SpaceService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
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
