package com.fairplay.team.repository;

import com.fairplay.team.entity.Team;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeamRepository extends JpaRepository<Team, Long> {

    List<Team> findBySpaceId(Long spaceId);
}
