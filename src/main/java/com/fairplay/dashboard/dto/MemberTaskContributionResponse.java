package com.fairplay.dashboard.dto;

import com.fairplay.task.dto.response.TaskDetailResponse.DeliverableSummary;
import com.fairplay.task.entity.TaskStatus;
import java.time.OffsetDateTime;
import java.util.List;

public record MemberTaskContributionResponse(Long taskId, String title, TaskStatus status, int weight,
                                             OffsetDateTime startAt, OffsetDateTime dueAt, int allocationPercent,
                                             String contributionDescription, OffsetDateTime contributionUpdatedAt,
                                             Long taskVersion, List<DeliverableSummary> deliverableSummary) { }
