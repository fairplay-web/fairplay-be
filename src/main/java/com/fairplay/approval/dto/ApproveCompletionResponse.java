package com.fairplay.approval.dto;

import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.task.entity.TaskStatus;
import java.time.OffsetDateTime;

public record ApproveCompletionResponse(Long id, ApprovalStatus status, OffsetDateTime decidedAt, TaskStatus taskStatus) {
}
