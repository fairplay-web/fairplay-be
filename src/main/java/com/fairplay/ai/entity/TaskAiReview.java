package com.fairplay.ai.entity;

import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import com.fairplay.ai.dto.AiReviewResponse.Status;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Getter
@Entity
@Table(name = "task_ai_reviews")
public class TaskAiReview {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(nullable = false) private Long taskId;
    @Column(nullable = false) private UUID requestedBy;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20) private Status status;
    @Column(name = "is_current", nullable = false) private boolean current;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String resultJson;
    @Enumerated(EnumType.STRING) @Column(length = 50) private FailureCode failureCode;
    private Long failureDeliverableId;
    private LocalDateTime completedAt;
    @Column(nullable = false) private int reviewPolicyVersion;
    @Column(nullable = false) private LocalDateTime createdAt;
    @Column(nullable = false) private LocalDateTime updatedAt;

    protected TaskAiReview() {}

    public TaskAiReview(Long taskId, UUID requestedBy, int reviewPolicyVersion, LocalDateTime now) {
        this.taskId = taskId;
        this.requestedBy = requestedBy;
        this.reviewPolicyVersion = reviewPolicyVersion;
        this.status = Status.PENDING;
        this.current = true;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public boolean isActive() { return status == Status.PENDING || status == Status.PROCESSING; }
    public void start(LocalDateTime now) { status = Status.PROCESSING; updatedAt = now; }
    public void complete(String resultJson, LocalDateTime now) {
        status = Status.COMPLETED;
        this.resultJson = resultJson;
        completedAt = now;
        updatedAt = now;
    }
    public void fail(FailureCode code, Long deliverableId, LocalDateTime now) {
        status = Status.FAILED;
        resultJson = null;
        failureCode = code;
        failureDeliverableId = deliverableId;
        updatedAt = now;
    }
}
