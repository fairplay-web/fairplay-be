package com.fairplay.assistant;

import java.util.UUID;

public record AssistantContext(UUID userId, long spaceId, View view, Scope scope, Long teamId) {
    public enum View { MEMBER, MANAGER }
    public enum Scope { MY, TEAM, SPACE }
    public Scope changeScope() { return teamId == null ? Scope.SPACE : Scope.TEAM; }
}
