package com.fairplay.task.dto.response;

import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.dashboard.repository.MemberContributionRepository.LinkedDeliverable;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.entity.Task;
import java.util.List;
import java.time.LocalDateTime;
import java.util.UUID;

public record TaskDetailResponse(
        TaskResponse task,
        List<DeliverableSummary> deliverableSummary,
        List<TaskContribution> contributions,
        DelayReason delayReason
) {
    public record DelayReason(String text, UUID authorId, String authorName, LocalDateTime updatedAt) {
        public static DelayReason from(Task task, String authorName) {
            return new DelayReason(task.getDelayReason(), task.getDelayReasonAuthorId(), authorName, task.getDelayReasonUpdatedAt());
        }
    }

    public record DeliverableSummary(Long id, String title, String type, Long version) {
        public static DeliverableSummary from(LinkedDeliverable deliverable) {
            return new DeliverableSummary(deliverable.getId(), deliverable.getTitle(),
                    deliverable.getType().name(), deliverable.getVersion());
        }

        public static DeliverableSummary from(Deliverable deliverable) {
            return new DeliverableSummary(deliverable.getId(), deliverable.getTitle(),
                    deliverable.getType().name(), deliverable.getVersion());
        }
    }

    public record TaskContribution(UUID userId, String contributionDescription, LocalDateTime contributionUpdatedAt) {
        public static TaskContribution from(TaskAssignment assignment) {
            return new TaskContribution(assignment.getUserId(), assignment.getContributionDescription(),
                    assignment.getContributionUpdatedAt());
        }
    }
}
