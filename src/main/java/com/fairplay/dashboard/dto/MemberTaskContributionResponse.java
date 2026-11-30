package com.fairplay.dashboard.dto;

import com.fairplay.dashboard.repository.MemberContributionRepository.AssignedTask;
import com.fairplay.task.dto.response.TaskDetailResponse.DeliverableSummary;
import com.fairplay.task.entity.TaskStatus;
import java.time.LocalDateTime;
import java.util.List;

public record MemberTaskContributionResponse(Long taskId, String title, TaskStatus status, int weight,
                                             int estimatedMinutes, LocalDateTime startAt, LocalDateTime dueAt,
                                             int allocationPercent,
                                             String contributionDescription, LocalDateTime contributionUpdatedAt,
                                             Long taskVersion, List<DeliverableSummary> deliverableSummary) {
    public static MemberTaskContributionResponse from(AssignedTask task, int estimatedMinutes,
            List<DeliverableSummary> deliverables) {
        return new MemberTaskContributionResponse(task.getTaskId(), task.getTitle(), task.getStatus(), task.getWeight(),
                estimatedMinutes, task.getStartAt(), task.getDueAt(), task.getAllocationPercent(),
                task.getContributionDescription(), task.getContributionUpdatedAt(), task.getTaskVersion(), deliverables);
    }
}
