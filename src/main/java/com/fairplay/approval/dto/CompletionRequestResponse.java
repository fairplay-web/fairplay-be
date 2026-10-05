package com.fairplay.approval.dto;

import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.entity.TaskApproval;
import java.time.OffsetDateTime;
import java.util.UUID;

public record CompletionRequestResponse(Long id, Long taskId, ApprovalStatus status, UUID reviewerId,
                                        OffsetDateTime requestedAt) {
    public static CompletionRequestResponse from(TaskApproval approval) {
        return new CompletionRequestResponse(approval.getId(), approval.getTaskId(), approval.getStatus(),
                approval.getReviewerId(), approval.getRequestedAt());
    }
}
