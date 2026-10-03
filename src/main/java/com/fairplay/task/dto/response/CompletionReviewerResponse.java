package com.fairplay.task.dto.response;

import java.util.UUID;

public record CompletionReviewerResponse(Long taskId, UUID reviewerId, Long version) {
}
