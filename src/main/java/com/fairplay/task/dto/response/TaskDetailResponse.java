package com.fairplay.task.dto.response;

import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.task.entity.TaskAssignment;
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
        public static DeliverableSummary from(Deliverable deliverable) {
            return new DeliverableSummary(deliverable.getId(), deliverable.getTitle(),
                    deliverable.getCategory().name(), deliverable.getType().name(), deliverable.getVersion());
        }
    }

    public record TaskContribution(UUID userId, String contributionDescription, OffsetDateTime contributionUpdatedAt) {
        public static TaskContribution from(TaskAssignment assignment) {
            return new TaskContribution(assignment.getUserId(), assignment.getContributionDescription(),
                    assignment.getContributionUpdatedAt());
        }
    }
}
