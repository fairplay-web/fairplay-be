package com.fairplay.team.entity;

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
@Table(name = "teams")
public class Team {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "space_id", nullable = false)
    private Long spaceId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "leader_id", nullable = false)
    private UUID leaderId;

    @Column(name = "deputy_id")
    private UUID deputyId;

    @Column(name = "membership_version", nullable = false)
    private Long membershipVersion;

    @Column(nullable = false)
    private OffsetDateTime createdAt;

    protected Team() {
    }

    public Team(Long spaceId, String name, UUID leaderId, OffsetDateTime now) {
        this.spaceId = spaceId;
        this.name = name;
        this.leaderId = leaderId;
        this.membershipVersion = 0L;
        this.createdAt = now;
    }

    public void assignDeputy(UUID deputyId) {
        this.deputyId = deputyId;
    }

    public void transferLeadership(UUID nextLeaderId) {
        this.leaderId = nextLeaderId;
        if (nextLeaderId.equals(deputyId)) deputyId = null;
    }

    public void clearDeputyIf(UUID userId) {
        if (userId.equals(deputyId)) deputyId = null;
    }

    public void incrementMembershipVersion() { membershipVersion++; }
}
