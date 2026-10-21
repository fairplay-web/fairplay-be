package com.fairplay.space.entity;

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
        name = "space_memberships",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_space_membership_space_user",
                        columnNames = {"space_id", "user_id"}
                )
        }
)
public class SpaceMembership {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "space_id", nullable = false)
    private Long spaceId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SpaceMemberRole role;

    @Column(nullable = false)
    private LocalDateTime joinedAt;

    protected SpaceMembership() {
    }

    public SpaceMembership(Long spaceId, UUID userId, SpaceMemberRole role) {
        this(spaceId, userId, role, LocalDateTime.now(ZoneId.of("Asia/Seoul")));
    }

    public SpaceMembership(Long spaceId, UUID userId, SpaceMemberRole role, LocalDateTime joinedAt) {
        this.spaceId = spaceId;
        this.userId = userId;
        this.role = role;
        this.joinedAt = joinedAt;
    }
}
