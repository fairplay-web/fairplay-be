package com.fairplay.report.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.report.dto.ReportResponse;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.exception.ReportException;
import com.fairplay.report.repository.ContributionReportRepository;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TeamReportService {
    private final ContributionReportRepository contributionReportRepository;
    private final TeamRepository teamRepository;
    private final SpaceRepository spaceRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final MembershipAccess membershipAccess;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final ReportInputService reportInputService;
    private final ReportWriter reportWriter;
    private final ReportCalculator reportCalculator;

    public record Creation(ReportResponse response, boolean created) { }

    public Creation generate(UUID userId, Long teamId, ReportWeights requestedWeights) {
        Team team = requireTeam(teamId);
        membershipAccess.requireSpaceManager(team.getSpaceId(), userId);
        // 같은 스페이스의 서로 다른 팀도 최초 생성 비율을 하나로 확정한다.
        Space space = spaceRepository.findByIdForUpdate(team.getSpaceId()).orElseThrow(SpaceException::spaceNotFound);
        // 업무 변경의 공유 잠금이 해제된 뒤 입력을 읽어 마감 직전 완료까지 반영한다.
        teamLifecycleGuard.acquireExclusiveTeamLock(teamId);
        team = requireTeam(teamId);
        ReportWeights weights = reportWriter.confirmWeights(space, requestedWeights);
        Optional<ContributionReport> existing = contributionReportRepository.findByTeamId(teamId);
        if (existing.isPresent()) return new Creation(buildResponse(existing.get(), userId, true), false);

        ContributionReport report = reportWriter.create(userId, team, weights);
        return new Creation(buildResponse(report, userId, true), true);
    }

    @Transactional(readOnly = true)
    public ReportResponse get(UUID userId, Long teamId) {
        Team team = requireTeam(teamId);
        boolean isManager = spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), userId, SpaceMemberRole.MANAGER);
        if (!isManager) membershipAccess.requireApprovedTeamMember(teamId, userId);
        return contributionReportRepository.findByTeamId(teamId)
                .filter(report -> isManager || report.getStatus() == ReportStatus.PUBLISHED)
                .map(report -> buildResponse(report, userId, isManager)).orElse(null);
    }

    public ReportResponse publish(UUID userId, Long reportId) {
        Long teamId = contributionReportRepository.findTeamIdById(reportId).orElseThrow(ReportException::notFound);
        teamLifecycleGuard.acquireExclusiveTeamLock(teamId);
        ContributionReport report = contributionReportRepository.findById(reportId).orElseThrow(ReportException::notFound);
        Team team = requireTeam(teamId);
        membershipAccess.requireSpaceManager(team.getSpaceId(), userId);
        if (report.getStatus() == ReportStatus.PUBLISHED) return buildResponse(report, userId, true);
        reportInputService.requirePublicationReady(team);
        reportWriter.publish(userId, report);
        return buildResponse(report, userId, true);
    }

    private ReportResponse buildResponse(ContributionReport report, UUID viewerId, boolean isManager) {
        return ReportResponse.from(report, viewerId, isManager, reportCalculator.summarizeWorkload(report.getSnapshot()));
    }

    private Team requireTeam(Long teamId) { return teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound); }
}
