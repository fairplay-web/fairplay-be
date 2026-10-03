package com.fairplay.team.dto.response;

import java.util.UUID;

public record TeamMemberResponse(UUID userId, String name, boolean isLeader, boolean isDeputy) {
}
