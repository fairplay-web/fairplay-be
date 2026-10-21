package com.fairplay.team.dto.response;

import com.fairplay.team.entity.TeamDeletionConsentDecision;

import java.time.LocalDateTime;
import java.util.UUID;

public record TeamDeletionConsentSummaryResponse(UUID userId, String name,
                                                  LocalDateTime consentedAt, TeamDeletionConsentDecision decision) { }
