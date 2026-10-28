package com.fairplay.report.repository;

import com.fairplay.report.entity.ContributionReport;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ContributionReportRepository extends JpaRepository<ContributionReport, Long> {
    Optional<ContributionReport> findByTeamId(Long teamId);

    @Query("select report from ContributionReport report where report.teamId in (select team.id from Team team where team.spaceId = :spaceId)")
    List<ContributionReport> findBySpaceId(@Param("spaceId") Long spaceId);

    @Query("select report.teamId from ContributionReport report where report.id = :id")
    Optional<Long> findTeamIdById(@Param("id") Long id);
}
