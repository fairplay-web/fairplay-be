package com.fairplay.team.repository;

import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeamMembershipRepository extends JpaRepository<TeamMembership, Long> {

    boolean existsByTeamIdAndUserId(Long teamId, UUID userId);

    boolean existsByTeamIdAndUserIdAndStatus(Long teamId, UUID userId, TeamMembershipStatus status);

    boolean existsBySpaceIdAndUserIdAndStatus(Long spaceId, UUID userId, TeamMembershipStatus status);

    List<TeamMembership> findByTeamIdAndStatus(Long teamId, TeamMembershipStatus status);
}
