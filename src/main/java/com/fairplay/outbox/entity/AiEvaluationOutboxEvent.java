package com.fairplay.outbox.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(name = "outbox_events")
public class AiEvaluationOutboxEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false, unique = true)
    private Long approvalId;
    @Column(nullable = false, length = 32)
    private String eventType;
    @Column(nullable = false, length = 32)
    private String status;
    @Column(nullable = false)
    private int attempts;
    @Column(nullable = false)
    private OffsetDateTime availableAt;
    private UUID leaseToken;
    private OffsetDateTime leaseUntil;
    @Column(nullable = false)
    private OffsetDateTime createdAt;
    @Column(nullable = false)
    private OffsetDateTime updatedAt;

    protected AiEvaluationOutboxEvent() {
    }

    public AiEvaluationOutboxEvent(Long approvalId, OffsetDateTime now) {
        this.approvalId = approvalId;
        this.eventType = "TASK_APPROVED";
        this.status = "QUEUED";
        this.availableAt = now;
        this.createdAt = now;
        this.updatedAt = now;
    }
}
