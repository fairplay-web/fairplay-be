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
        boolean needsRoundAssessment = publishedTeamCount < currentTeams.size();
        ClosedRounds closedRounds = needsRoundAssessment ? reportInputService.loadClosedRounds(spaceId) : null;
        ReportWeights weights = effectiveWeights(space);
        List<TeamReport> teamResponses = currentTeams.stream()
                .map(team -> buildOverviewTeamReport(team, existing.get(team.getId()), weights, closedRounds)).toList();
        return buildResponse(space, weights, existing.size(), publishedTeamCount, teamResponses);
    }

    public SpaceReportResponse generate(UUID managerId, Long spaceId, ReportWeights requestedWeights) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = requireTeams(spaceId);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        boolean shouldGenerate = existing.isEmpty();
        if (shouldGenerate) {
            // 마감 직전에 허용된 작업 변경까지 끝난 뒤 리포트 입력을 읽는다.
            currentTeams.forEach(team -> teamLifecycleGuard.acquireExclusiveTeamLock(team.getId()));
        }
        int publishedTeamCount = countPublishedReports(existing);
        ReportWeights weights = reportWriter.confirmWeights(space, requestedWeights);
        boolean needsPublicationAssessment = !shouldGenerate && publishedTeamCount != currentTeams.size();
        ClosedRounds closedRounds = shouldGenerate || needsPublicationAssessment
                ? reportInputService.loadClosedRounds(spaceId) : null;
        // 한 팀의 생성이 실패하면 전체 요청과 비율 확정을 롤백한다.
        if (shouldGenerate) {
            for (Team team : currentTeams) {
                existing.put(team.getId(), reportWriter.create(managerId, team, weights, closedRounds));
            }
        }
        List<TeamReport> teamResponses = currentTeams.stream().map(team -> {
            ContributionReport report = existing.get(team.getId());
            List<ReportBlockReason> publication = needsPublicationAssessment
                    ? reportInputService.publicationBlockReasons(team, closedRounds) : List.of();
            return buildTeamReport(team, report, List.of(), publication);
        }).toList();
        return buildResponse(space, weights, existing.size(), publishedTeamCount, teamResponses);
    }

    public SpaceReportResponse publish(UUID managerId, Long spaceId) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = requireTeams(spaceId);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        int publishedTeamCount = countPublishedReports(existing);
        if (existing.isEmpty()) throw ReportException.reportsNotGenerated();
        if (publishedTeamCount == 0) {
            // 모든 팀이 준비된 뒤 전체를 공개한다.
            ClosedRounds closedRounds = reportInputService.loadClosedRounds(spaceId);
            currentTeams.forEach(team -> reportInputService.requirePublicationReady(team, closedRounds));
            for (Team team : currentTeams) reportWriter.publish(managerId, existing.get(team.getId()));
            publishedTeamCount = currentTeams.size();
        }
        List<TeamReport> teamResponses = currentTeams.stream()
                .map(team -> buildTeamReport(team, existing.get(team.getId()), List.of(), List.of())).toList();
        return buildResponse(space, effectiveWeights(space), existing.size(), publishedTeamCount, teamResponses);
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
