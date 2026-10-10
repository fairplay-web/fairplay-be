package com.fairplay.team.dto.response;

import java.util.UUID;

public record TeamMemberResponse(UUID userId, String name, Role role) {
    public enum Role { LEADER, DEPUTY, MEMBER }
}
