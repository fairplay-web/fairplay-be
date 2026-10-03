package com.fairplay.task.dto.response;

import java.util.List;

public record TaskDetailResponse(
        TaskResponse task,
        List<DeliverableSummary> deliverableSummary,
        String approvalStatus
) {
    public record DeliverableSummary(Long id, String title, String category, String type, Long version) {
    }
}
