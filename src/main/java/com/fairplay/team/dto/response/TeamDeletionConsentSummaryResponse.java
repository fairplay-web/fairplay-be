package com.fairplay.team.dto.response;

import java.time.OffsetDateTime;
import java.util.UUID;

public record TeamDeletionConsentSummaryResponse(UUID userId, String name, boolean consented,
                                                  OffsetDateTime consentedAt) { }
