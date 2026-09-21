package com.fairplay.team.dto.request;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record AssignDeputyRequest(
        @NotNull UUID userId
) {
}
