package com.fairplay.team.dto.response;

import com.fairplay.team.entity.TeamDeletionConsentDecision;
import com.fairplay.team.entity.TeamDeletionConsent;

import java.time.LocalDateTime;
import java.util.UUID;

public record TeamDeletionConsentSummaryResponse(UUID userId, String name,
                                                  LocalDateTime consentedAt, TeamDeletionConsentDecision decision) {
    public static TeamDeletionConsentSummaryResponse from(TeamDeletionConsent consent, String name) {
        return new TeamDeletionConsentSummaryResponse(consent.getUserId(), name, consent.getConsentedAt(), consent.getDecision());
    }
}
