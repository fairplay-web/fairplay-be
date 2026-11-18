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
        ReportWeights weights = effectiveWeights(space);
        if (!existing.isEmpty()) return buildSavedReportsResponse(space, weights, currentTeams, existing);

        ClosedRounds closedRounds = currentTeams.isEmpty() ? null : reportInputService.loadClosedRounds(spaceId);
        List<TeamReport> teamResponses = currentTeams.stream()
                .map(team -> buildTeamReport(team, null, reportInputService.generationBlockReasons(team, weights, closedRounds)))
                .toList();
        return buildResponse(space, weights, 0, 0, teamResponses);
    }

    public SpaceReportResponse generate(UUID managerId, Long spaceId, ReportWeights requestedWeights) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = requireTeams(spaceId);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        ReportWeights weights = reportWriter.confirmWeights(space, requestedWeights);
        if (existing.isEmpty()) {
            // 마감 직전에 허용된 작업 변경까지 끝난 뒤 리포트 입력을 읽는다.
            currentTeams.forEach(team -> teamLifecycleGuard.acquireExclusiveTeamLock(team.getId()));
            ClosedRounds closedRounds = reportInputService.loadClosedRounds(spaceId);
            for (Team team : currentTeams) {
                existing.put(team.getId(), reportWriter.create(managerId, team, weights, closedRounds));
            }
        }
        return buildSavedReportsResponse(space, weights, currentTeams, existing);
    }

    public SpaceReportResponse publish(UUID managerId, Long spaceId) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = requireTeams(spaceId);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        if (existing.isEmpty()) throw ReportException.reportsNotGenerated();
        if (existing.values().stream().noneMatch(this::isPublished)) {
            for (Team team : currentTeams) reportWriter.publish(managerId, existing.get(team.getId()));
        }
        return buildSavedReportsResponse(space, effectiveWeights(space), currentTeams, existing);
    }

    private Space lockSpace(UUID managerId, Long spaceId) {
        Space space = spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
        membershipAccess.requireSpaceManager(spaceId, managerId);
        return space;
    }

    private List<Team> requireTeams(Long spaceId) {
        List<Team> currentTeams = orderedTeams(spaceId);
        if (currentTeams.isEmpty()) throw ReportException.teamsEmpty();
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

    private SpaceReportResponse buildSavedReportsResponse(Space space, ReportWeights weights, List<Team> teams,
                                                          Map<Long, ContributionReport> reportsByTeamId) {
        int publishedTeamCount = (int) reportsByTeamId.values().stream().filter(this::isPublished).count();
        List<TeamReport> teamResponses = teams.stream()
                .map(team -> buildTeamReport(team, reportsByTeamId.get(team.getId()), List.of())).toList();
        return buildResponse(space, weights, reportsByTeamId.size(), publishedTeamCount, teamResponses);
    }

    private SpaceReportResponse buildResponse(Space space, ReportWeights weights,
                                              int generatedTeamCount, int publishedTeamCount, List<TeamReport> teamResponses) {
        List<ReportBlockReason> generation = collectGenerationBlockReasons(teamResponses);
        List<ReportBlockReason> publication = collectPublicationBlockReasons(teamResponses);
        return new SpaceReportResponse(space.getId(), teamResponses.size(), generatedTeamCount, publishedTeamCount,
                weights, space.getReportWeights() != null, generation.isEmpty(), generation,
                publication.isEmpty(), publication, teamResponses);
    }

    private TeamReport buildTeamReport(Team team, ContributionReport report, List<ReportBlockReason> generation) {
        List<ReportBlockReason> publication = report == null ? List.of(ReportBlockReason.REPORT_NOT_GENERATED) : List.of();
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
