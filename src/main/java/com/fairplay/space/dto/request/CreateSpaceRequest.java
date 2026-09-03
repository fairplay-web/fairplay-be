package com.fairplay.space.dto.request;

import com.fairplay.space.entity.SpaceStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;

public record CreateSpaceRequest(
        @NotBlank String name,
        String description,
        @NotNull LocalDateTime startAt,
        @NotNull LocalDateTime endAt,
        @NotNull SpaceStatus status
) {
}
