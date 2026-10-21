package com.fairplay.task.dto.response;

import com.fairplay.task.entity.TaskAssignment;
import java.time.LocalDateTime;
import java.util.UUID;

public record TaskContributionResponse(Long taskId, UUID userId, String contributionDescription,
                                       LocalDateTime contributionUpdatedAt, Long version) {
    public static TaskContributionResponse from(TaskAssignment assignment, Long taskVersion) {
        return new TaskContributionResponse(assignment.getTaskId(), assignment.getUserId(),
                assignment.getContributionDescription(), assignment.getContributionUpdatedAt(), taskVersion);
    }
}
