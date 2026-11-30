package com.fairplay.team.dto.response;

import com.fairplay.team.entity.TeamDeletionRequestStatus;
import com.fairplay.team.entity.TeamDeletionRequest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record TeamDeletionRequestResponse(Long id, Long teamId, TeamDeletionRequestStatus status, Long version,
                                          UUID requestedBy, LocalDateTime requestedAt, boolean canDelete, int taskCount,
                                          int deliverableCount, List<TeamDeletionConsentSummaryResponse> members,
                                          boolean workFrozen) {
    public static TeamDeletionRequestResponse from(TeamDeletionRequest request, TeamDeletionRequestStatus status,
            boolean canDelete, List<TeamDeletionConsentSummaryResponse> members, boolean workFrozen) {
        return new TeamDeletionRequestResponse(request.getId(), request.getTeamId(), status, request.getVersion(),
                request.getRequestedBy(), request.getRequestedAt(), canDelete, request.getTaskCount(),
                request.getDeliverableCount(), members, workFrozen);
    }
}
