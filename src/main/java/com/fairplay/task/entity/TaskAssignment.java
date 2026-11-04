package com.fairplay.task.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.Getter;

@Getter
@Entity
@Table(name = "task_assignments")
public class TaskAssignment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "task_id", nullable = false)
    private Long taskId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "allocation_percent", nullable = false)
    private int allocationPercent;

    @Column(length = 1000)
    private String contributionDescription;

    private LocalDateTime contributionUpdatedAt;

    private LocalDateTime leftTeamAt;

    protected TaskAssignment() {
    }

    public TaskAssignment(Long taskId, UUID userId, int allocationPercent) {
        this.taskId = taskId;
        this.userId = userId;
        this.allocationPercent = allocationPercent;
    }

    public void recordTeamDeparture(LocalDateTime now) {
        this.leftTeamAt = now;
    }

    public void changeAllocation(int allocationPercent) {
        this.allocationPercent = allocationPercent;
    }

    public boolean reviseContribution(String description, LocalDateTime now) {
        if (Objects.equals(contributionDescription, description)) return false;
        this.contributionDescription = description;
        this.contributionUpdatedAt = description == null ? null : now;
        return true;
    }
}
