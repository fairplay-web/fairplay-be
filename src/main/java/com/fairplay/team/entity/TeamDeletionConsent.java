package com.fairplay.team.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(name = "team_deletion_consents")
@IdClass(TeamDeletionConsent.Key.class)
public class TeamDeletionConsent {
    @Id @Column(name = "request_id") private Long requestId;
    @Id @Column(name = "user_id") private UUID userId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16) private TeamDeletionConsentDecision decision;
    private OffsetDateTime consentedAt;

    protected TeamDeletionConsent() { }

    public TeamDeletionConsent(Long requestId, UUID userId) {
        this.requestId = requestId;
        this.userId = userId;
        this.decision = TeamDeletionConsentDecision.UNANSWERED;
    }

    public boolean isAgreed() {
        return decision == TeamDeletionConsentDecision.AGREED;
    }

    public boolean setAgreed(boolean agree, OffsetDateTime now) {
        TeamDeletionConsentDecision nextDecision = agree
                ? TeamDeletionConsentDecision.AGREED : TeamDeletionConsentDecision.REJECTED;
        if (decision == nextDecision) return false;
        decision = nextDecision;
        consentedAt = agree ? now : null;
        return true;
    }

    public static class Key implements Serializable {
        private Long requestId;
        private UUID userId;
        public Key() { }
        public Key(Long requestId, UUID userId) { this.requestId = requestId; this.userId = userId; }
        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Key key)) return false;
            return Objects.equals(requestId, key.requestId) && Objects.equals(userId, key.userId);
        }
        @Override public int hashCode() { return Objects.hash(requestId, userId); }
    }
}
