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
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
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
    private LocalDateTime opensAt;
    @Column(nullable = false)
    private LocalDateTime closesAt;
    @Column(name = "opened_at")
    private LocalDateTime openedAt;
    @Column(name = "reminder_schedule_id", nullable = false)
    private UUID reminderScheduleId = UUID.randomUUID();
    @Column(nullable = false)
    private boolean workHistoryAvailable = true;
    private LocalDateTime workSnapshotAt;
    @Column(nullable = false)
    private boolean legacyReportCutoff;
    @Version
    private Long version;

    protected EvaluationRound() {
    }

    public EvaluationRound(Long spaceId, EvaluationRoundType type, LocalDateTime opensAt, LocalDateTime closesAt) {
        this.spaceId = spaceId;
        this.type = type;
        this.status = EvaluationRoundStatus.DRAFT;
        this.opensAt = opensAt;
        this.closesAt = closesAt;
    }

    public void reviseDraftWindow(LocalDateTime opensAt, LocalDateTime closesAt) {
        requireStatus(EvaluationRoundStatus.DRAFT);
        this.opensAt = opensAt;
        reviseClosingTime(closesAt);
    }

    public LocalDateTime reportCutoffAt() {
        return legacyReportCutoff ? closesAt : opensAt;
    }

    public void reviseDraftClosingTime(LocalDateTime closesAt) {
        requireStatus(EvaluationRoundStatus.DRAFT);
        reviseClosingTime(closesAt);
    }

    public void reviseOpenClosingTime(LocalDateTime closesAt, LocalDateTime now) {
        requireStatus(EvaluationRoundStatus.OPEN);
        if (!now.isBefore(this.closesAt)) throw EvaluationException.roundOutsideWindow();
        reviseClosingTime(closesAt);
    }

    private void reviseClosingTime(LocalDateTime closesAt) {
        if (!this.closesAt.plusNanos(500).truncatedTo(ChronoUnit.MICROS)
                .equals(closesAt.plusNanos(500).truncatedTo(ChronoUnit.MICROS))) {
            reminderScheduleId = UUID.randomUUID();
        }
        this.closesAt = closesAt;
    }

    public void open(LocalDateTime now) {
        requireStatus(EvaluationRoundStatus.DRAFT);
        if (now.isBefore(opensAt) || !now.isBefore(closesAt)) throw EvaluationException.roundOutsideWindow();
        status = EvaluationRoundStatus.OPEN;
        openedAt = now;
    }

    public boolean closeIfExpired(LocalDateTime now) {
        if (status != EvaluationRoundStatus.OPEN || now.isBefore(closesAt)) return false;
        status = EvaluationRoundStatus.CLOSED;
        return true;
    }

    public void recordWorkSnapshot() {
        workSnapshotAt = closesAt;
    }

    public EvaluationRoundStatus statusAt(LocalDateTime asOf) {
        if (status == EvaluationRoundStatus.OPEN && !asOf.isBefore(closesAt)) {
            return EvaluationRoundStatus.CLOSED;
        }
        return status;
    }

    public void requireOpenBeforeClosingTime(LocalDateTime now) {
        if (statusAt(now) != EvaluationRoundStatus.OPEN) throw EvaluationException.roundClosed();
    }

    private void requireStatus(EvaluationRoundStatus expectedStatus) {
        if (status != expectedStatus) throw EvaluationException.invalidRoundState();
    }
}
