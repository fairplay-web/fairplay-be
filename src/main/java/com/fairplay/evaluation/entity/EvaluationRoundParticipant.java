package com.fairplay.evaluation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(name = "evaluation_round_participants", uniqueConstraints = @UniqueConstraint(
        name = "uk_evaluation_round_participant", columnNames = {"round_id", "user_id"}))
public class EvaluationRoundParticipant {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "round_id", nullable = false)
    private Long roundId;
    @Column(name = "user_id", nullable = false)
    private UUID userId;
    @Column(name = "team_id", nullable = false)
    private Long teamId;
    @Column(name = "submitted_at")
    private OffsetDateTime submittedAt;

    protected EvaluationRoundParticipant() {
    }

    public EvaluationRoundParticipant(Long roundId, UUID userId, Long teamId) {
        this.roundId = roundId;
        this.userId = userId;
        this.teamId = teamId;
    }

    public void submit(OffsetDateTime submittedAt) {
        if (this.submittedAt == null) this.submittedAt = submittedAt;
    }
}
