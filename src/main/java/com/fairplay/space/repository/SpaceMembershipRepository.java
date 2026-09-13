package com.fairplay.space.repository;

import com.fairplay.space.entity.SpaceMembership;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpaceMembershipRepository extends JpaRepository<SpaceMembership, Long> {

    boolean existsBySpaceIdAndUserId(Long spaceId, Long userId);

    List<SpaceMembership> findByUserId(Long userId);
}
