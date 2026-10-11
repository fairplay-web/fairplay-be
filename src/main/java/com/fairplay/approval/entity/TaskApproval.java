package com.fairplay.approval.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(name = "task_approvals")
public class TaskApproval {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private Long taskId;
    @Column(nullable = false)
    private UUID requesterId;
    @Column(nullable = false)
    private UUID reviewerId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 32)
    private ReviewerSelectionType reviewerSelectionType;
    @Column(nullable = false)
    private Long taskVersion;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16)
    private ApprovalStatus status;
    @Column(length = 500)
    private String reason;
    @Column(nullable = false)
    private OffsetDateTime requestedAt;
    private OffsetDateTime decidedAt;

    protected TaskApproval() {
    }

    public TaskApproval(Long taskId, UUID requesterId, UUID reviewerId, ReviewerSelectionType reviewerSelectionType,
                        Long taskVersion, OffsetDateTime requestedAt) {
        this.taskId = taskId;
        this.requesterId = requesterId;
        this.reviewerId = reviewerId;
        this.reviewerSelectionType = reviewerSelectionType;
        this.taskVersion = taskVersion;
        this.status = ApprovalStatus.PENDING;
        this.requestedAt = requestedAt;
    }

    public void approve(OffsetDateTime decidedAt) {
        this.status = ApprovalStatus.APPROVED;
        this.reason = null;
        this.decidedAt = decidedAt;
    }

    public void reject(String reason, OffsetDateTime decidedAt) {
        this.status = ApprovalStatus.REJECTED;
        this.reason = reason;
        this.decidedAt = decidedAt;
    }
}
