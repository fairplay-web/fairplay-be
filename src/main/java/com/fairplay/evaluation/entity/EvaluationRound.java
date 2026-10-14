package com.fairplay.evaluation.entity;

import com.fairplay.evaluation.exception.EvaluationException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.OffsetDateTime;
import lombok.Getter;

@Getter
@Entity
@Table(name = "evaluation_rounds", uniqueConstraints = @UniqueConstraint(
        name = "uk_evaluation_round_space_type", columnNames = {"space_id", "type"}))
public class EvaluationRound {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "space_id", nullable = false)
    private Long spaceId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EvaluationRoundType type;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EvaluationRoundStatus status;
    @Column(nullable = false)
    private OffsetDateTime opensAt;
    @Column(nullable = false)
    private OffsetDateTime closesAt;
    @Version
    private Long version;

    protected EvaluationRound() {
    }

    public EvaluationRound(Long spaceId, EvaluationRoundType type, OffsetDateTime opensAt, OffsetDateTime closesAt) {
        this.spaceId = spaceId;
        this.type = type;
        this.status = EvaluationRoundStatus.DRAFT;
        this.opensAt = opensAt;
        this.closesAt = closesAt;
    }

    public void reviseDraftWindow(OffsetDateTime opensAt, OffsetDateTime closesAt) {
        requireStatus(EvaluationRoundStatus.DRAFT);
        this.opensAt = opensAt;
        this.closesAt = closesAt;
    }

    public void reviseOpenClosingTime(OffsetDateTime closesAt, OffsetDateTime now) {
        requireStatus(EvaluationRoundStatus.OPEN);
        if (!now.isBefore(this.closesAt)) throw EvaluationException.roundOutsideWindow();
        this.closesAt = closesAt;
    }

    public void open(OffsetDateTime now) {
        requireStatus(EvaluationRoundStatus.DRAFT);
        if (now.isBefore(opensAt) || !now.isBefore(closesAt)) throw EvaluationException.roundOutsideWindow();
        status = EvaluationRoundStatus.OPEN;
    }

    public boolean closeIfExpired(OffsetDateTime now) {
        if (status != EvaluationRoundStatus.OPEN || now.isBefore(closesAt)) return false;
        status = EvaluationRoundStatus.CLOSED;
        return true;
    }

    public EvaluationRoundStatus statusAt(OffsetDateTime asOf) {
        if (status == EvaluationRoundStatus.OPEN && !asOf.isBefore(closesAt)) {
            return EvaluationRoundStatus.CLOSED;
        }
        return status;
    }

    public void requireOpenBeforeClosingTime(OffsetDateTime now) {
        closeIfExpired(now);
        if (status != EvaluationRoundStatus.OPEN) throw EvaluationException.roundClosed();
    }

    private void requireStatus(EvaluationRoundStatus expectedStatus) {
        if (status != expectedStatus) throw EvaluationException.invalidRoundState();
    }
}
