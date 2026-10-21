package com.fairplay.team.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(
        name = "team_memberships",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_team_membership_team_user",
                        columnNames = {"team_id", "user_id"}
                )
        }
)
public class TeamMembership {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "team_id", nullable = false)
    private Long teamId;

    @Column(name = "space_id", nullable = false)
    private Long spaceId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TeamMembershipStatus status;

    @Column(nullable = false)
    private LocalDateTime requestedAt;

    private LocalDateTime decidedAt;

    protected TeamMembership() {
    }

    public TeamMembership(Long teamId, Long spaceId, UUID userId, TeamMembershipStatus status) {
        this(teamId, spaceId, userId, status, LocalDateTime.now(ZoneId.of("Asia/Seoul")));
    }

    public TeamMembership(Long teamId, Long spaceId, UUID userId, TeamMembershipStatus status, LocalDateTime now) {
        this.teamId = teamId;
        this.spaceId = spaceId;
        this.userId = userId;
        this.status = status;
        this.requestedAt = now;
        this.decidedAt = status == TeamMembershipStatus.PENDING ? null : this.requestedAt;
    }

    public void decide(TeamMembershipStatus status, LocalDateTime now) {
        this.status = status;
        this.decidedAt = now;
    }

    public void reapply(LocalDateTime now) {
        this.status = TeamMembershipStatus.PENDING;
        this.requestedAt = now;
        this.decidedAt = null;
    }
}
