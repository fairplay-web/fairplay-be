package com.fairplay.report.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.report.dto.ReportBlockReason;
import com.fairplay.report.dto.SpaceReportResponse;
import com.fairplay.report.dto.SpaceReportResponse.TeamReport;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.exception.ReportException;
import com.fairplay.report.repository.ContributionReportRepository;
import com.fairplay.space.entity.Space;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class SpaceReportService {
    private final SpaceRepository spaces;
    private final TeamRepository teams;
    private final ContributionReportRepository reports;
    private final MembershipAccess access;
    private final TeamLifecycleGuard lifecycleGuard;
    private final ReportInputService inputs;
    private final ReportService teamReports;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SpaceReportResponse get(UUID managerId, Long spaceId) {
        Space space = spaces.findById(spaceId).orElseThrow(SpaceException::spaceNotFound);
        access.requireSpaceManager(spaceId, managerId);
        return response(space, orderedTeams(spaceId));
    }

    public SpaceReportResponse generate(UUID managerId, Long spaceId, ReportWeights requestedWeights) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = lockTeams(spaceId);
        // 기존 팀별 생성과 같은 트랜잭션을 공유하여 한 팀의 실패도 비율·리포트·감사를 전부 롤백한다.
        for (Team team : currentTeams) teamReports.generate(managerId, team.getId(), requestedWeights);
        return response(space, currentTeams);
    }

    public SpaceReportResponse publish(UUID managerId, Long spaceId) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = lockTeams(spaceId);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        // 전체 리포트가 준비되기 전에는 어느 팀도 새로 공개하지 않는다.
        for (Team team : currentTeams) {
            ContributionReport report = existing.get(team.getId());
            if (report == null) throw ReportException.reportsNotGenerated();
            if (report.getStatus() != ReportStatus.PUBLISHED) inputs.requirePublicationReady(team);
        }
        for (Team team : currentTeams) teamReports.publish(managerId, existing.get(team.getId()).getId());
        return response(space, currentTeams);
    }

    private Space lockSpace(UUID managerId, Long spaceId) {
        Space space = spaces.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
        access.requireSpaceManager(spaceId, managerId);
        return space;
    }

    private List<Team> lockTeams(Long spaceId) {
        List<Team> currentTeams = orderedTeams(spaceId);
        if (currentTeams.isEmpty()) throw ReportException.teamsEmpty();
        // 팀 생성·삭제는 스페이스 잠금과 직렬화하고 모든 팀 게이트를 같은 순서로 획득한다.
        currentTeams.forEach(team -> lifecycleGuard.lifecycle(team.getId()));
        return currentTeams;
    }

    private List<Team> orderedTeams(Long spaceId) {
        return teams.findBySpaceIdOrderByCreatedAtDescIdDesc(spaceId).stream()
                .sorted(Comparator.comparing(Team::getId)).toList();
    }

    private Map<Long, ContributionReport> reportMap(Long spaceId) {
        return reports.findBySpaceId(spaceId).stream().collect(Collectors.toMap(ContributionReport::getTeamId, Function.identity()));
    }

    private SpaceReportResponse response(Space space, List<Team> currentTeams) {
        Map<Long, ContributionReport> existing = reportMap(space.getId());
        ReportWeights weights = space.getReportWeights() == null ? ReportWeights.defaults() : space.getReportWeights();
        List<TeamReport> teamResponses = currentTeams.stream().map(team -> {
            ContributionReport report = existing.get(team.getId());
            List<ReportBlockReason> generation = report == null ? inputs.generationBlockReasons(team, weights) : List.of();
            List<ReportBlockReason> publication = report == null ? List.of(ReportBlockReason.REPORT_NOT_GENERATED)
                    : report.getStatus() == ReportStatus.PUBLISHED ? List.of() : inputs.publicationBlockReasons(team);
            return new TeamReport(team.getId(), team.getName(), report == null ? null : report.getId(),
                    report == null ? null : report.getStatus(), report == null ? null : report.getCreatedAt(),
                    report == null ? null : report.getPublishedAt(), generation.isEmpty(), generation,
                    publication.isEmpty(), publication);
        }).toList();
        List<ReportBlockReason> generation = currentTeams.isEmpty() ? List.of(ReportBlockReason.NO_TEAMS)
                : teamResponses.stream().flatMap(team -> team.generationBlockReasons().stream()).distinct().toList();
        List<ReportBlockReason> publication = currentTeams.isEmpty() ? List.of(ReportBlockReason.NO_TEAMS)
                : teamResponses.stream().flatMap(team -> team.publicationBlockReasons().stream()).distinct().toList();
        return new SpaceReportResponse(space.getId(), currentTeams.size(), existing.size(),
                (int) existing.values().stream().filter(report -> report.getStatus() == ReportStatus.PUBLISHED).count(),
                weights, space.getReportWeights() != null, generation.isEmpty(), generation,
                publication.isEmpty(), publication, teamResponses);
    }
}
