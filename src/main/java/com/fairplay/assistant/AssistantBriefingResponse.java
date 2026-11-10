package com.fairplay.assistant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record AssistantBriefingResponse(long spaceId, View view, Scope scope, Long teamId, LocalDateTime asOf,
        long badgeCount, Attention attention, Changes changes, UUID briefingToken,
        LocalDateTime lastAcknowledgedAt, boolean isFirstVisit) {
    public record Attention(long overdueTaskCount, long dueSoonTaskCount, List<PendingEvaluation> pendingEvaluations,
                            long overdueTeamCount) {}
    public record PendingEvaluation(long roundId, String roundType, long spaceId, long teamId,
                                    String teamName, LocalDateTime closesAt) {}
    public record Changes(List<Change> items, long totalCount, String nextCursor) {}
    public record Actor(UUID userId, String name) {}
    public record Change(String targetType, long targetId, Long teamId, String teamName, String title,
                         List<String> changeTypes, List<Actor> actors, String fromStatus, String toStatus,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Long newCommentCount, LocalDateTime lastChangedAt) {}
    public record Acknowledged(LocalDateTime acknowledgedThroughAt, View view, Scope scope, Long teamId) {}
}
