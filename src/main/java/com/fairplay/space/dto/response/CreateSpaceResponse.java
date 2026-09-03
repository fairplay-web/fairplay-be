package com.fairplay.space.dto.response;

import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceStatus;
import java.time.LocalDateTime;

public record CreateSpaceResponse(
        Long id,
        String name,
        String description,
        LocalDateTime startAt,
        LocalDateTime endAt,
        SpaceStatus status
) {
    public static CreateSpaceResponse from(Space space) {
        return new CreateSpaceResponse(
                space.getId(),
                space.getName(),
                space.getDescription(),
                space.getStartAt(),
                space.getEndAt(),
                space.getStatus()
        );
    }
}
