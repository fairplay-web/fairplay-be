package com.fairplay.space.repository;

import com.fairplay.space.entity.SpaceMembership;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpaceMembershipRepository extends JpaRepository<SpaceMembership, Long> {

    boolean existsBySpaceIdAndUserId(Long spaceId, UUID userId);

    List<SpaceMembership> findByUserId(UUID userId);
}
