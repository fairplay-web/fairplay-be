package com.fairplay.space.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import lombok.Getter;

@Getter
@Entity
@Table(name = "space_join_codes")
public class SpaceJoinCode {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long spaceId;

    @Column(nullable = false, unique = true, length = 30)
    private String code;

    @Column(nullable = false)
    private OffsetDateTime createdAt;

    @Column(nullable = false)
    private OffsetDateTime expiresAt;

    protected SpaceJoinCode() {
    }

    public SpaceJoinCode(Long spaceId, String code, OffsetDateTime expiresAt) {
        this.spaceId = spaceId;
        this.code = code;
        this.createdAt = OffsetDateTime.now(ZoneOffset.UTC);
        this.expiresAt = expiresAt;
    }

    public boolean isExpired() {
        return !OffsetDateTime.now(ZoneOffset.UTC).isBefore(expiresAt);
    }
}
