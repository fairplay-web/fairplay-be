package com.fairplay.task.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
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

    protected TaskAssignment() {
    }

    public TaskAssignment(Long taskId, UUID userId, int allocationPercent) {
        this.taskId = taskId;
        this.userId = userId;
        this.allocationPercent = allocationPercent;
    }
}
