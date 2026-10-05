package com.fairplay.team.repository;

import com.fairplay.team.entity.TeamDeletionConsent;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeamDeletionConsentRepository extends JpaRepository<TeamDeletionConsent, TeamDeletionConsent.Key> {
    List<TeamDeletionConsent> findByRequestId(Long requestId);
    Optional<TeamDeletionConsent> findByRequestIdAndUserId(Long requestId, UUID userId);
    List<TeamDeletionConsent> findByRequestIdAndUserIdIn(Long requestId, Collection<UUID> userIds);
}
