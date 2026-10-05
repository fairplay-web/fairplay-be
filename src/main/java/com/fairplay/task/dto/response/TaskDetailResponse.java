package com.fairplay.task.dto.response;

import java.util.List;
import java.time.OffsetDateTime;
import java.util.UUID;

public record TaskDetailResponse(
        TaskResponse task,
        List<DeliverableSummary> deliverableSummary,
        String approvalStatus,
        List<TaskContribution> contributions
) {
    public record DeliverableSummary(Long id, String title, String category, String type, Long version) {
    }

    public record TaskContribution(UUID userId, String contributionDescription, OffsetDateTime contributionUpdatedAt) {
    }
}
