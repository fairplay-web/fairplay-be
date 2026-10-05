package com.fairplay.task.dto.response;

import java.time.OffsetDateTime;
import java.util.UUID;

public record TaskContributionResponse(Long taskId, UUID userId, String contributionDescription,
                                       OffsetDateTime contributionUpdatedAt, Long version) {
}
