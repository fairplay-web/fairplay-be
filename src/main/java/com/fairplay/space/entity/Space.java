package com.fairplay.space.entity;

import com.fairplay.space.exception.SpaceException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Getter;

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
    private OffsetDateTime startAt;
    @Column(nullable = false)
    private OffsetDateTime endAt;
    private OffsetDateTime teamBuildingOpensAt;
    private OffsetDateTime teamBuildingClosesAt;
    private OffsetDateTime membershipLockedAt;
    @Version
    private Long version;
    @Column(nullable = false)
    private OffsetDateTime createdAt;
    @Column(nullable = false)
    private OffsetDateTime updatedAt;

    protected Space() {
    }

    public Space(UUID managerId, String name, String description, OffsetDateTime startAt,
                 OffsetDateTime endAt, OffsetDateTime now) {
        this.managerId = managerId;
        this.name = name;
        this.description = description;
        this.startAt = startAt;
        this.endAt = endAt;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public TeamBuildingStatus teamBuildingStatus(OffsetDateTime now) {
        if (membershipLockedAt != null) return TeamBuildingStatus.LOCKED;
        if (teamBuildingOpensAt == null) return TeamBuildingStatus.NOT_CONFIGURED;
        if (now.isBefore(teamBuildingOpensAt)) return TeamBuildingStatus.SCHEDULED;
        if (!now.isBefore(teamBuildingClosesAt)) return TeamBuildingStatus.CLOSED;
        return TeamBuildingStatus.OPEN;
    }

    public void requireTeamBuildingOpen(OffsetDateTime now) {
        switch (teamBuildingStatus(now)) {
            case LOCKED -> throw SpaceException.membershipLocked();
            case NOT_CONFIGURED -> throw SpaceException.teamBuildingNotConfigured();
            case SCHEDULED, CLOSED -> throw SpaceException.teamBuildingClosed();
            case OPEN -> { }
        }
    }

    public void requireTeamBuildingPeriodEditable(Long expectedVersion) {
        if (!version.equals(expectedVersion)) throw SpaceException.versionConflict();
        if (membershipLockedAt != null) throw SpaceException.membershipLocked();
    }

    public void lockMembership(OffsetDateTime now) {
        if (membershipLockedAt == null) {
            membershipLockedAt = now;
            updatedAt = now;
        }
    }

}
