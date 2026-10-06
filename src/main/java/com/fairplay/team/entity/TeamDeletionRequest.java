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
@Table(name = "team_deletion_requests")
public class TeamDeletionRequest {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false, unique = true)
    private Long teamId;
    @Column(nullable = false)
    private UUID requestedBy;
    @Column(nullable = false)
    private OffsetDateTime requestedAt;
    @Column(nullable = false)
    private Long targetMembershipVersion;
    @Column(nullable = false, length = 64)
    private String scopeHash;
    @Column(nullable = false)
    private int taskCount;
    @Column(nullable = false)
    private int deliverableCount;
    @Column(nullable = false)
    private Long version;

    @Column(nullable = false)
    private boolean invalidated;

    @Column(nullable = false)
    private boolean cancelled;

    protected TeamDeletionRequest() { }

    public TeamDeletionRequest(Long teamId, UUID requestedBy, OffsetDateTime requestedAt,
                               Long targetMembershipVersion, String scopeHash, int taskCount,
                               int deliverableCount) {
        this.teamId = teamId;
        this.requestedBy = requestedBy;
        this.requestedAt = requestedAt;
        this.targetMembershipVersion = targetMembershipVersion;
        this.scopeHash = scopeHash;
        this.taskCount = taskCount;
        this.deliverableCount = deliverableCount;
        this.version = 0L;
    }

    public void incrementVersion() { version++; }
    public void cancel() { cancelled = true; }
}
