package com.fairplay.team.dto.response;

import com.fairplay.team.entity.TeamDeletionConsentDecision;

import java.time.OffsetDateTime;
import java.util.UUID;

public record TeamDeletionConsentSummaryResponse(UUID userId, String name,
                                                  OffsetDateTime consentedAt, TeamDeletionConsentDecision decision) { }
