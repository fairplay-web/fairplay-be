package com.fairplay.evaluation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Getter
@Entity
@Table(name = "peer_evaluations", uniqueConstraints = @UniqueConstraint(
        name = "uk_peer_evaluation_round_evaluator_target", columnNames = {"round_id", "evaluator_id", "target_id"}))
public class PeerEvaluation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "round_id", nullable = false)
    private Long roundId;
    @Column(name = "evaluator_id", nullable = false)
    private UUID evaluatorId;
    @Column(name = "target_id", nullable = false)
    private UUID targetId;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "scores_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Integer> scores;
    @Column(length = 500)
    private String reason;
    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected PeerEvaluation() {
    }

    public PeerEvaluation(Long roundId, UUID evaluatorId, UUID targetId, Map<String, Integer> scores,
                          String reason, OffsetDateTime updatedAt) {
        this.roundId = roundId;
        this.evaluatorId = evaluatorId;
        this.targetId = targetId;
        this.scores = scores;
        this.reason = reason;
        this.updatedAt = updatedAt;
    }

    public void revise(Map<String, Integer> scores, String reason, OffsetDateTime updatedAt) {
        this.scores = scores;
        this.reason = reason;
        this.updatedAt = updatedAt;
    }
}
