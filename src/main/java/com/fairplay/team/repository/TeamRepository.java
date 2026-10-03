package com.fairplay.team.repository;

import com.fairplay.team.entity.Team;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeamRepository extends JpaRepository<Team, Long> {

    List<Team> findBySpaceIdOrderByCreatedAtDescIdDesc(Long spaceId);

    @Query("select t.spaceId from Team t where t.id = :id")
    Optional<Long> findSpaceIdById(@Param("id") Long id);
}
