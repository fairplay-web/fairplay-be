package com.fairplay.space.entity;

import com.fairplay.space.exception.SpaceException;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.exception.ReportException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Getter
@Entity
@Table(name = "spaces")
public class Space {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private UUID managerId;
    @Column(nullable = false, length = 100)
    private String name;
    @Column(length = 500)
    private String description;
    @Column(nullable = false)
    private LocalDateTime startAt;
    @Column(nullable = false)
    private LocalDateTime endAt;
    private LocalDateTime teamBuildingOpensAt;
    private LocalDateTime teamBuildingClosesAt;
    private LocalDateTime membershipLockedAt;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "report_weights", columnDefinition = "jsonb")
    private ReportWeights reportWeights;
    @Version
    private Long version;
    @Column(nullable = false)
    private LocalDateTime createdAt;
    @Column(nullable = false)
    private LocalDateTime updatedAt;

    protected Space() {
    }

    public Space(UUID managerId, String name, String description, LocalDateTime startAt,
                 LocalDateTime endAt, LocalDateTime now) {
        this.managerId = managerId;
        this.name = name;
        this.description = description;
        this.startAt = startAt;
        this.endAt = endAt;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public TeamBuildingStatus teamBuildingStatus(LocalDateTime now) {
        if (membershipLockedAt != null) return TeamBuildingStatus.LOCKED;
        if (teamBuildingOpensAt == null) return TeamBuildingStatus.NOT_CONFIGURED;
        if (now.isBefore(teamBuildingOpensAt)) return TeamBuildingStatus.SCHEDULED;
        if (!now.isBefore(teamBuildingClosesAt)) return TeamBuildingStatus.CLOSED;
        return TeamBuildingStatus.OPEN;
    }

    public void requireTeamBuildingOpen(LocalDateTime now) {
        switch (teamBuildingStatus(now)) {
            case LOCKED -> throw SpaceException.membershipLocked();
            case NOT_CONFIGURED -> throw SpaceException.teamBuildingNotConfigured();
            case SCHEDULED, CLOSED -> throw SpaceException.teamBuildingClosed();
            case OPEN -> { }
        }
    }

    public boolean isMembershipLocked() {
        return membershipLockedAt != null;
    }

    public void requireMembershipUnlocked() {
        if (isMembershipLocked()) throw SpaceException.membershipLocked();
    }

    public void requireTeamBuildingPeriodEditable(Long expectedVersion) {
        if (!version.equals(expectedVersion)) throw SpaceException.versionConflict();
        if (membershipLockedAt != null) throw SpaceException.membershipLocked();
    }

    public void lockMembership(LocalDateTime now) {
        if (membershipLockedAt == null) {
            membershipLockedAt = now;
            updatedAt = now;
        }
    }

    public void confirmReportWeights(ReportWeights weights, LocalDateTime now) {
        if (reportWeights != null && !reportWeights.equals(weights)) throw ReportException.weightsLocked();
        if (reportWeights == null) {
            reportWeights = weights;
            updatedAt = now;
        }
    }

}
