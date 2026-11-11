package com.fairplay.task.entity;

import com.fairplay.task.exception.TaskException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(name = "tasks")
public class Task {
    private static final int MINUTES_PER_WEIGHT_UNIT = 30;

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
    private LocalDateTime dueAt;

    @Column(name = "start_at", nullable = false)
    private LocalDateTime startAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TaskStatus status;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(nullable = false)
    private LocalDateTime lastActivityAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "delay_reason", length = 500)
    private String delayReason;

    @Column(name = "delay_reason_author_id")
    private UUID delayReasonAuthorId;

    @Column(name = "delay_reason_updated_at")
    private LocalDateTime delayReasonUpdatedAt;

    public static int calculateWeightFromEstimatedMinutes(Integer estimatedMinutes) {
        if (estimatedMinutes == null || estimatedMinutes < MINUTES_PER_WEIGHT_UNIT
                || estimatedMinutes % MINUTES_PER_WEIGHT_UNIT != 0) {
            throw TaskException.invalidEstimatedMinutes();
        }
        return estimatedMinutes / MINUTES_PER_WEIGHT_UNIT;
    }

    public static int estimatedMinutesFromWeight(int weight) {
        return Math.multiplyExact(weight, MINUTES_PER_WEIGHT_UNIT);
    }

    public int getEstimatedMinutes() {
        return estimatedMinutesFromWeight(weight);
    }

    protected Task() {
    }

    public Task(Long teamId, String title, String description, int weight, LocalDateTime startAt, LocalDateTime dueAt,
                LocalDateTime now) {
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
    }
}
