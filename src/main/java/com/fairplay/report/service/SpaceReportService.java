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
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.function.SingletonSupplier;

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
        Supplier<ClosedRounds> closedRoundsSupplier = SingletonSupplier.of(() -> reportInputService.loadClosedRoundsForOverview(spaceId));
        return buildResponse(space, orderedTeams(spaceId), reportMap(spaceId), closedRoundsSupplier);
    }

    public SpaceReportResponse generate(UUID managerId, Long spaceId, ReportWeights requestedWeights) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = lockTeams(spaceId);
        ReportWeights weights = reportWriter.confirmWeights(space, requestedWeights);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        // 단건과 같은 저장 로직을 사용하며 한 팀의 실패도 전체 요청과 비율 확정을 롤백한다.
        for (Team team : currentTeams) {
            if (!existing.containsKey(team.getId())) {
                existing.put(team.getId(), reportWriter.create(managerId, team, weights));
            }
        }
        return buildResponse(space, currentTeams, existing, () -> reportInputService.loadClosedRoundsForCommand(spaceId));
    }

    public SpaceReportResponse publish(UUID managerId, Long spaceId) {
        Space space = lockSpace(managerId, spaceId);
        List<Team> currentTeams = lockTeams(spaceId);
        Map<Long, ContributionReport> existing = reportMap(spaceId);
        // 전체 리포트가 준비되기 전에는 어느 팀도 새로 공개하지 않는다.
        for (Team team : currentTeams) {
            ContributionReport report = existing.get(team.getId());
            if (report == null) throw ReportException.reportsNotGenerated();
            if (report.getStatus() != ReportStatus.PUBLISHED) reportInputService.requirePublicationReady(team);
        }
        for (Team team : currentTeams) reportWriter.publish(managerId, existing.get(team.getId()));
        return buildResponse(space, currentTeams, existing, () -> reportInputService.loadClosedRoundsForCommand(spaceId));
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

    private SpaceReportResponse buildResponse(Space space, List<Team> currentTeams, Map<Long, ContributionReport> existing,
                                              Supplier<ClosedRounds> closedRoundsSupplier) {
        ReportWeights weights = space.getReportWeights() == null ? ReportWeights.defaults() : space.getReportWeights();
        List<TeamReport> teamResponses = currentTeams.stream()
                .map(team -> buildTeamReport(team, existing.get(team.getId()), weights, closedRoundsSupplier)).toList();
        List<ReportBlockReason> generation = collectGenerationBlockReasons(teamResponses);
        List<ReportBlockReason> publication = collectPublicationBlockReasons(teamResponses);
        return new SpaceReportResponse(space.getId(), currentTeams.size(), existing.size(),
                (int) existing.values().stream().filter(report -> report.getStatus() == ReportStatus.PUBLISHED).count(),
                weights, space.getReportWeights() != null, generation.isEmpty(), generation,
                publication.isEmpty(), publication, teamResponses);
    }

    private TeamReport buildTeamReport(Team team, ContributionReport report, ReportWeights weights,
                                       Supplier<ClosedRounds> closedRoundsSupplier) {
        List<ReportBlockReason> generation = report == null
                ? reportInputService.generationBlockReasons(team, weights, closedRoundsSupplier.get()) : List.of();
        List<ReportBlockReason> publication = publicationBlockReasons(team, report, closedRoundsSupplier);
        return new TeamReport(team.getId(), team.getName(), report == null ? null : report.getId(),
                report == null ? null : report.getStatus(), report == null ? null : report.getCreatedAt(),
                report == null ? null : report.getPublishedAt(), generation.isEmpty(), generation,
                publication.isEmpty(), publication);
    }

    private List<ReportBlockReason> publicationBlockReasons(Team team, ContributionReport report,
                                                           Supplier<ClosedRounds> closedRoundsSupplier) {
        if (report == null) return List.of(ReportBlockReason.REPORT_NOT_GENERATED);
        if (report.getStatus() == ReportStatus.PUBLISHED) return List.of();
        return reportInputService.publicationBlockReasons(team, closedRoundsSupplier.get());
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
