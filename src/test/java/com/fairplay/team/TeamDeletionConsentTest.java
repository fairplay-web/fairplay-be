package com.fairplay.team;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.team.entity.TeamDeletionConsent;
import com.fairplay.team.entity.TeamDeletionConsentDecision;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TeamDeletionConsentTest {
    @Test
    @DisplayName("동의를 반복해도 최초 동의 시각을 유지한다")
    void repeatedAgreementPreservesOriginalConsentTime() {
        // given
        TeamDeletionConsent consent = new TeamDeletionConsent(1L, UUID.randomUUID());
        LocalDateTime agreedAt = LocalDateTime.of(2026, 11, 22, 18, 0);

        // when
        boolean hasFirstDecisionChanged = consent.agree(agreedAt);
        boolean hasRepeatedDecisionChanged = consent.agree(agreedAt.plusMinutes(1));

        // then
        assertThat(hasFirstDecisionChanged).isTrue();
        assertThat(hasRepeatedDecisionChanged).isFalse();
        assertThat(consent.getDecision()).isEqualTo(TeamDeletionConsentDecision.AGREED);
        assertThat(consent.isAgreed()).isTrue();
        assertThat(consent.getConsentedAt()).isEqualTo(agreedAt);
    }

    @Test
    @DisplayName("동의 후 거절하면 동의 시각을 비우고 반복 거절은 상태를 유지한다")
    void rejectionClearsConsentTimeAndRemainsIdempotent() {
        // given
        TeamDeletionConsent consent = new TeamDeletionConsent(1L, UUID.randomUUID());
        consent.agree(LocalDateTime.of(2026, 11, 22, 18, 0));

        // when
        boolean hasFirstDecisionChanged = consent.reject();
        boolean hasRepeatedDecisionChanged = consent.reject();

        // then
        assertThat(hasFirstDecisionChanged).isTrue();
        assertThat(hasRepeatedDecisionChanged).isFalse();
        assertThat(consent.getDecision()).isEqualTo(TeamDeletionConsentDecision.REJECTED);
        assertThat(consent.isAgreed()).isFalse();
        assertThat(consent.getConsentedAt()).isNull();
    }
}
