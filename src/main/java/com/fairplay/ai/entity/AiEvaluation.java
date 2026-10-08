package com.fairplay.ai.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Getter
@Entity
@Table(name = "task_ai_evaluations")
public class AiEvaluation {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private Long taskId;
    @Column(nullable = false, unique = true)
    private Long approvalId;
    @Column(nullable = false, length = 20)
    private String status;
    @Column(precision = 5, scale = 2)
    private BigDecimal score;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String resultJson;
    @Column(length = 50)
    private String failureCode;
    @Column(nullable = false, length = 150)
    private String model;
    @Column(nullable = false, length = 200)
    private String supportedExtensions;
    @Column(nullable = false)
    private long maxInputBytes;
    @Column(nullable = false)
    private OffsetDateTime createdAt;
    @Column(nullable = false)
    private OffsetDateTime updatedAt;

    protected AiEvaluation() {
    }
}
