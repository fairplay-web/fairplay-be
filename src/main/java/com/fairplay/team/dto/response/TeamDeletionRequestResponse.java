package com.fairplay.team.dto.response;

import com.fairplay.team.entity.TeamDeletionRequestStatus;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record TeamDeletionRequestResponse(Long id, Long teamId, TeamDeletionRequestStatus status, Long version,
                                          UUID requestedBy, OffsetDateTime requestedAt, int requiredCount,
                                          int agreedCount, boolean myConsented, boolean canDelete, int taskCount,
                                          int deliverableCount, List<TeamDeletionConsentSummaryResponse> members,
                                          boolean workFrozen) { }
