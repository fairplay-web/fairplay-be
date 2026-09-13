package com.fairplay.team.dto.request;

import com.fairplay.team.entity.TeamMembershipStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateTeamApplicationRequest(
        @NotNull TeamMembershipStatus status
) {
}
