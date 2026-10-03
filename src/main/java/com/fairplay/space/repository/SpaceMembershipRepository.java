package com.fairplay.space.repository;

import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.entity.SpaceMemberRole;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpaceMembershipRepository extends JpaRepository<SpaceMembership, Long> {

    boolean existsBySpaceIdAndUserId(Long spaceId, UUID userId);

    boolean existsBySpaceIdAndUserIdAndRole(Long spaceId, UUID userId, SpaceMemberRole role);

    Optional<SpaceMembership> findBySpaceIdAndUserId(Long spaceId, UUID userId);

    List<SpaceMembership> findByUserIdOrderByJoinedAtDescSpaceIdDesc(UUID userId);
}
