package com.fairplay.report.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.report.dto.ReportBlockReason;
import com.fairplay.report.dto.SpaceReportResponse.TeamReport;
import com.fairplay.report.dto.SpaceReportResponse;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.exception.ReportException;
import com.fairplay.report.repository.ContributionReportRepository;
import com.fairplay.report.service.ReportInputService.ClosedRounds;
import com.fairplay.space.entity.Space;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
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
    private final SpaceRepository spaceRepository;
    private final TeamRepository teamRepository;
    private final ContributionReportRepository contributionReportRepository;
    private final MembershipAccess membershipAccess;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final ReportInputService reportInputService;
    private final ReportWriter reportWriter;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SpaceReportResponse get(UUID managerId, Long spaceId) {
        Space space = spaceRepository.findById(spaceId).orElseThrow(SpaceException::spaceNotFound);
        membershipAccess.requireSpaceManager(spaceId, managerId);
        List<Team> currentTeams = orderedTeams(spaceId);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        int publishedTeamCount = countPublishedReports(existing);
        requireWholeSpaceState(currentTeams.size(), existing.size(), publishedTeamCount);
        boolean needsRoundAssessment = publishedTeamCount < currentTeams.size();
        ClosedRounds closedRounds = needsRoundAssessment ? reportInputService.loadClosedRoundsForOverview(spaceId) : null;
        ReportWeights weights = effectiveWeights(space);
        List<TeamReport> teamResponses = currentTeams.stream()
                .map(team -> buildOverviewTeamReport(team, existing.get(team.getId()), weights, closedRounds)).toList();
        return buildResponse(space, weights, existing.size(), publishedTeamCount, teamResponses);
    }

    public SpaceReportResponse generate(UUID managerId, Long spaceId, ReportWeights requestedWeights) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = lockTeams(spaceId);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        int publishedTeamCount = countPublishedReports(existing);
        requireWholeSpaceState(currentTeams.size(), existing.size(), publishedTeamCount);
        ReportWeights weights = reportWriter.confirmWeights(space, requestedWeights);
        // 한 팀의 생성이 실패하면 전체 요청과 비율 확정을 롤백한다.
        if (existing.isEmpty()) {
            for (Team team : currentTeams) {
                existing.put(team.getId(), reportWriter.create(managerId, team, weights));
            }
        }
        List<TeamReport> teamResponses = currentTeams.stream().map(team -> {
            ContributionReport report = existing.get(team.getId());
            List<ReportBlockReason> publication = publishedTeamCount == currentTeams.size()
                    ? List.of() : reportInputService.publicationBlockReasons(team);
            return buildTeamReport(team, report, List.of(), publication);
        }).toList();
        return buildResponse(space, weights, existing.size(), publishedTeamCount, teamResponses);
    }

    public SpaceReportResponse publish(UUID managerId, Long spaceId) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = lockTeams(spaceId);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        int publishedTeamCount = countPublishedReports(existing);
        requireWholeSpaceState(currentTeams.size(), existing.size(), publishedTeamCount);
        if (existing.isEmpty()) throw ReportException.reportsNotGenerated();
        if (publishedTeamCount == 0) {
            // 모든 팀이 준비된 뒤 전체를 공개한다.
            currentTeams.forEach(reportInputService::requirePublicationReady);
            for (Team team : currentTeams) reportWriter.publish(managerId, existing.get(team.getId()));
        }
        List<TeamReport> teamResponses = currentTeams.stream()
                .map(team -> buildTeamReport(team, existing.get(team.getId()), List.of(), List.of())).toList();
        return buildResponse(space, effectiveWeights(space), existing.size(), currentTeams.size(), teamResponses);
    }

    private void requireWholeSpaceState(int totalTeamCount, int generatedTeamCount, int publishedTeamCount) {
        if ((generatedTeamCount > 0 && generatedTeamCount < totalTeamCount)
                || (publishedTeamCount > 0 && publishedTeamCount < totalTeamCount)) {
            throw ReportException.inconsistentSpaceState();
        }
    }

    private Space lockSpace(UUID managerId, Long spaceId) {
        Space space = spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
        membershipAccess.requireSpaceManager(spaceId, managerId);
        return space;
    }

    private List<Team> lockTeams(Long spaceId) {
        List<Team> currentTeams = orderedTeams(spaceId);
        if (currentTeams.isEmpty()) throw ReportException.teamsEmpty();
        // 팀 생성·삭제는 스페이스 잠금과 직렬화하고 모든 팀 게이트를 같은 순서로 획득한다.
        currentTeams.forEach(team -> teamLifecycleGuard.acquireExclusiveTeamLock(team.getId()));
        return currentTeams;
    }

    private List<Team> orderedTeams(Long spaceId) {
        return teamRepository.findBySpaceIdOrderByIdAsc(spaceId);
    }

    private Map<Long, ContributionReport> reportMap(Long spaceId) {
        return contributionReportRepository.findBySpaceId(spaceId).stream().collect(Collectors.toMap(ContributionReport::getTeamId, Function.identity()));
    }

    private ReportWeights effectiveWeights(Space space) {
        return space.getReportWeights() == null ? ReportWeights.defaults() : space.getReportWeights();
    }

    private boolean isPublished(ContributionReport report) {
        return report.getStatus() == ReportStatus.PUBLISHED;
    }

    private int countPublishedReports(Map<Long, ContributionReport> existing) {
        return (int) existing.values().stream().filter(this::isPublished).count();
    }

    private SpaceReportResponse buildResponse(Space space, ReportWeights weights,
                                              int generatedTeamCount, int publishedTeamCount, List<TeamReport> teamResponses) {
        List<ReportBlockReason> generation = collectGenerationBlockReasons(teamResponses);
        List<ReportBlockReason> publication = collectPublicationBlockReasons(teamResponses);
        return new SpaceReportResponse(space.getId(), teamResponses.size(), generatedTeamCount, publishedTeamCount,
                weights, space.getReportWeights() != null, generation.isEmpty(), generation,
                publication.isEmpty(), publication, teamResponses);
    }

    private TeamReport buildOverviewTeamReport(Team team, ContributionReport report, ReportWeights weights,
                                               ClosedRounds closedRounds) {
        if (report == null) {
            return buildTeamReport(team, null, reportInputService.generationBlockReasons(team, weights, closedRounds),
                    List.of(ReportBlockReason.REPORT_NOT_GENERATED));
        }
        List<ReportBlockReason> publication = isPublished(report)
                ? List.of() : reportInputService.publicationBlockReasons(team, closedRounds);
        return buildTeamReport(team, report, List.of(), publication);
    }

    private TeamReport buildTeamReport(Team team, ContributionReport report, List<ReportBlockReason> generation,
                                       List<ReportBlockReason> publication) {
        return new TeamReport(team.getId(), team.getName(), report == null ? null : report.getId(),
                report == null ? null : report.getStatus(), report == null ? null : report.getCreatedAt(),
                report == null ? null : report.getPublishedAt(), generation.isEmpty(), generation,
                publication.isEmpty(), publication);
    }

    private List<ReportBlockReason> collectGenerationBlockReasons(List<TeamReport> teamResponses) {
        if (teamResponses.isEmpty()) return List.of(ReportBlockReason.NO_TEAMS);
        return teamResponses.stream().flatMap(team -> team.generationBlockReasons().stream()).distinct().toList();
    }

    private List<ReportBlockReason> collectPublicationBlockReasons(List<TeamReport> teamResponses) {
        if (teamResponses.isEmpty()) return List.of(ReportBlockReason.NO_TEAMS);
        return teamResponses.stream().flatMap(team -> team.publicationBlockReasons().stream()).distinct().toList();
    }
}
