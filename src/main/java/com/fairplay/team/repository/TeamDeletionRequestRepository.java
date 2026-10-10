package com.fairplay.team.repository;

import com.fairplay.team.entity.TeamDeletionRequest;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TeamDeletionRequestRepository extends JpaRepository<TeamDeletionRequest, Long> {
    Optional<TeamDeletionRequest> findByTeamId(Long teamId);

    @Query("select r.teamId from TeamDeletionRequest r where r.id = :id")
    Optional<Long> findTeamIdById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from TeamDeletionRequest r where r.id = :id")
    Optional<TeamDeletionRequest> findByIdForUpdate(@Param("id") Long id);
}
