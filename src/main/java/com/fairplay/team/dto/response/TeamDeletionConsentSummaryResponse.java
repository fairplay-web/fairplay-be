package com.fairplay.team.dto.response;

import com.fairplay.team.entity.TeamDeletionConsentDecision;

import java.time.OffsetDateTime;
import java.util.UUID;

public record TeamDeletionConsentSummaryResponse(UUID userId, String name, boolean consented,
                                                  OffsetDateTime consentedAt, TeamDeletionConsentDecision decision) { }
