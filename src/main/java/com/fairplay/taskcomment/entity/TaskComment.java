package com.fairplay.taskcomment.entity;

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
@Table(name = "task_comments")
public class TaskComment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "task_id", nullable = false)
    private Long taskId;

    @Column(name = "author_id", nullable = false)
    private UUID authorId;

    @Column(nullable = false, length = 2000)
    private String content;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected TaskComment() {
    }

    public TaskComment(Long taskId, UUID authorId, String content, OffsetDateTime now) {
        this.taskId = taskId;
        this.authorId = authorId;
        this.content = content;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void revise(String content, OffsetDateTime now) {
        this.content = content;
        this.updatedAt = now;
    }
}
