package com.fairplay.task.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(name = "tasks")
public class Task {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "team_id", nullable = false)
    private Long teamId;

    @Column(nullable = false, length = 100)
    private String title;

    @Column(nullable = false, length = 1000)
    private String description;

    @Column(nullable = false)
    private int weight;

    @Column(name = "due_at", nullable = false)
    private OffsetDateTime dueAt;

    @Column(name = "start_at", nullable = false)
    private OffsetDateTime startAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TaskStatus status;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @Column(nullable = false)
    private OffsetDateTime lastActivityAt;

    @Column(nullable = false)
    private UUID completionReviewerId;

    protected Task() {
    }

    public Task(Long teamId, String title, String description, int weight, OffsetDateTime startAt, OffsetDateTime dueAt,
                OffsetDateTime now, UUID completionReviewerId) {
        this.teamId = teamId;
        this.title = title;
        this.description = description;
        this.weight = weight;
        this.startAt = startAt;
        this.dueAt = dueAt;
        this.status = TaskStatus.TODO;
        this.createdAt = now;
        this.updatedAt = this.createdAt;
        this.lastActivityAt = now;
        this.completionReviewerId = completionReviewerId;
    }
}
