package com.fairplay.approval.dto;

import com.fairplay.approval.entity.ApprovalStatus;
import com.fairplay.approval.entity.TaskApproval;
import java.time.OffsetDateTime;
import java.util.UUID;

public record ApprovalResponse(Long id, Long taskId, ApprovalStatus status, UUID requesterId, UUID reviewerId,
                               String reason, OffsetDateTime requestedAt, OffsetDateTime decidedAt) {
    public static ApprovalResponse from(TaskApproval approval) {
        return new ApprovalResponse(approval.getId(), approval.getTaskId(), approval.getStatus(),
                approval.getRequesterId(), approval.getReviewerId(), approval.getReason(),
                approval.getRequestedAt(), approval.getDecidedAt());
    }
}
