package com.fairplay.approval.dto;

import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.task.entity.TaskStatus;

public record RejectCompletionResponse(Long id, ApprovalStatus status, String reason, TaskStatus taskStatus) {
}
