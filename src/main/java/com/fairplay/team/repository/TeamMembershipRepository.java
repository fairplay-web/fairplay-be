package com.fairplay.team.repository;

import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeamMembershipRepository extends JpaRepository<TeamMembership, Long> {

    boolean existsByTeamIdAndUserId(Long teamId, UUID userId);

    boolean existsByTeamIdAndUserIdAndStatus(Long teamId, UUID userId, TeamMembershipStatus status);

    boolean existsBySpaceIdAndUserIdAndStatus(Long spaceId, UUID userId, TeamMembershipStatus status);

    List<TeamMembership> findByTeamIdAndStatus(Long teamId, TeamMembershipStatus status);

    Optional<TeamMembership> findByTeamIdAndUserId(Long teamId, UUID userId);

    long countByTeamIdAndStatus(Long teamId, TeamMembershipStatus status);

    List<TeamMembership> findByTeamIdAndStatusOrderByRequestedAtDescIdDesc(Long teamId, TeamMembershipStatus status);

    void deleteByTeamIdAndUserId(Long teamId, UUID userId);

    @Query("select m.spaceId from TeamMembership m where m.id = :id")
    Optional<Long> findSpaceIdById(@Param("id") Long id);

    @Query("select m.userId from TeamMembership m where m.spaceId = :spaceId and m.status = :status")
    List<UUID> findUserIdsBySpaceIdAndStatus(@Param("spaceId") Long spaceId,
                                           @Param("status") TeamMembershipStatus status);
}
