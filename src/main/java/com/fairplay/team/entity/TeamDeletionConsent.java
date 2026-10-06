package com.fairplay.team.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
    @Column(nullable = false) private boolean agreed;
    @Column(nullable = false) private boolean responded;
    private OffsetDateTime consentedAt;

    protected TeamDeletionConsent() { }

    public TeamDeletionConsent(Long requestId, UUID userId, boolean agreed, OffsetDateTime now) {
        this.requestId = requestId;
        this.userId = userId;
        this.agreed = agreed;
        this.responded = agreed;
        this.consentedAt = agreed ? now : null;
    }

    public boolean setAgreed(boolean agreed, OffsetDateTime now) {
        if (responded && this.agreed == agreed) return false;
        this.responded = true;
        this.agreed = agreed;
        this.consentedAt = agreed ? now : null;
        return true;
    }

    public TeamDeletionConsentDecision getDecision() {
        return !responded ? TeamDeletionConsentDecision.UNANSWERED
                : agreed ? TeamDeletionConsentDecision.AGREED : TeamDeletionConsentDecision.REJECTED;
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
