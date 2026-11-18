package com.fairplay.team.repository;

import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeamMembershipRepository extends JpaRepository<TeamMembership, Long> {

    boolean existsByTeamIdAndUserIdAndStatus(Long teamId, UUID userId, TeamMembershipStatus status);

    boolean existsBySpaceIdAndUserIdAndStatus(Long spaceId, UUID userId, TeamMembershipStatus status);

    List<TeamMembership> findByTeamIdAndStatus(Long teamId, TeamMembershipStatus status);

    List<TeamMembership> findBySpaceIdAndStatus(Long spaceId, TeamMembershipStatus status);

    Optional<TeamMembership> findByTeamIdAndUserId(Long teamId, UUID userId);

    List<TeamMembership> findBySpaceIdAndUserIdOrderByTeamIdAsc(Long spaceId, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from TeamMembership m where m.teamId = :teamId and m.userId = :userId")
    Optional<TeamMembership> findByTeamIdAndUserIdForUpdate(@Param("teamId") Long teamId, @Param("userId") UUID userId);

    long countByTeamIdAndStatus(Long teamId, TeamMembershipStatus status);

    List<TeamMembership> findByTeamIdAndStatusOrderByRequestedAtDescIdDesc(Long teamId, TeamMembershipStatus status);

    void deleteByTeamIdAndUserId(Long teamId, UUID userId);

    @Query("select m.spaceId from TeamMembership m where m.id = :id")
    Optional<Long> findSpaceIdById(@Param("id") Long id);

    @Query("""
            select m.userId from TeamMembership m
            where m.spaceId = :spaceId and m.status = :status and m.userId in :userIds
            """)
    Set<UUID> findUserIdsBySpaceIdAndStatusAndUserIdIn(@Param("spaceId") Long spaceId,
            @Param("status") TeamMembershipStatus status, @Param("userIds") Collection<UUID> userIds);
}
