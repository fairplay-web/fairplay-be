package com.fairplay.team.repository;

import com.fairplay.team.entity.Team;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TeamRepository extends JpaRepository<Team, Long> {

    long countBySpaceId(Long spaceId);

    List<Team> findBySpaceIdOrderByCreatedAtDescIdDesc(Long spaceId);
    List<Team> findBySpaceIdOrderByIdAsc(Long spaceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Team t where t.id = :id")
    Optional<Team> findByIdForUpdate(@Param("id") Long id);

    @Query("select t.spaceId from Team t where t.id = :id")
    Optional<Long> findSpaceIdById(@Param("id") Long id);
}
