package com.fairplay.team.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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

    @Column(nullable = false)
    private OffsetDateTime createdAt;

    protected Team() {
    }

    public Team(Long spaceId, String name, UUID leaderId) {
        this.spaceId = spaceId;
        this.name = name;
        this.leaderId = leaderId;
        this.createdAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public void assignDeputy(UUID deputyId) {
        this.deputyId = deputyId;
    }
}
