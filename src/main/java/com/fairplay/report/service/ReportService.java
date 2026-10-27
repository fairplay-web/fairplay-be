package com.fairplay.report.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.notification.NotificationEvents;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.report.dto.ReportResponse;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportSnapshot;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.exception.ReportException;
import com.fairplay.report.repository.ContributionReportRepository;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.Space;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class ReportService {
    private final ContributionReportRepository reportRepository;
    private final TeamRepository teamRepository;
    private final SpaceRepository spaceRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final MembershipAccess membershipAccess;
    private final TeamLifecycleGuard lifecycleGuard;
    private final ReportInputService inputService;
    private final ActivityLogService activityLogs;
    private final Clock clock;
    private final NotificationEvents notifications;

    public record Creation(ReportResponse response, boolean created) { }

    public Creation generate(UUID userId, Long teamId, ReportWeights requestedWeights) {
        Team team = requireTeam(teamId);
        membershipAccess.requireSpaceManager(team.getSpaceId(), userId);
        // 같은 스페이스의 서로 다른 팀도 최초 생성 비율을 하나로 확정한다.
        Space space = spaceRepository.findByIdForUpdate(team.getSpaceId()).orElseThrow(SpaceException::spaceNotFound);
        // 업무 변경의 공유 잠금이 해제된 뒤 입력을 읽어 마감 직전 완료까지 반영한다.
        lifecycleGuard.lifecycle(teamId);
        team = requireTeam(teamId);
        ReportWeights weights = requestedWeights == null ? space.getReportWeights() : requestedWeights;
        if (weights == null) weights = ReportWeights.defaults();
        space.confirmReportWeights(weights, now());
        Optional<ContributionReport> existing = reportRepository.findByTeamId(teamId);
        if (existing.isPresent()) return new Creation(ReportResponse.from(existing.get(), userId, true), false);

        ReportSnapshot snapshot = inputService.calculateSnapshot(team, weights);
        ContributionReport report = reportRepository.saveAndFlush(new ContributionReport(teamId, snapshot, now()));
        recordActivity(userId, "CONTRIBUTION_REPORT_CREATED", report);
        return new Creation(ReportResponse.from(report, userId, true), true);
    }

    @Transactional(readOnly = true)
    public ReportResponse get(UUID userId, Long teamId) {
        Team team = requireTeam(teamId);
        boolean isManager = spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), userId, SpaceMemberRole.MANAGER);
        if (!isManager) membershipAccess.requireApprovedTeamMember(teamId, userId);
        return reportRepository.findByTeamId(teamId)
                .filter(report -> isManager || report.getStatus() == ReportStatus.PUBLISHED)
                .map(report -> ReportResponse.from(report, userId, isManager)).orElse(null);
    }

    public ReportResponse publish(UUID userId, Long reportId) {
        Long teamId = reportRepository.findTeamIdById(reportId).orElseThrow(ReportException::notFound);
        lifecycleGuard.lifecycle(teamId);
        ContributionReport report = reportRepository.findById(reportId).orElseThrow(ReportException::notFound);
        Team team = requireTeam(teamId);
        membershipAccess.requireSpaceManager(team.getSpaceId(), userId);
        if (report.getStatus() == ReportStatus.PUBLISHED) return ReportResponse.from(report, userId, true);
        inputService.requirePublicationReady(team);
        report.publish(now());
        recordActivity(userId, "CONTRIBUTION_REPORT_PUBLISHED", report);
        notifications.reportPublished(userId, teamId, reportId);
        return ReportResponse.from(report, userId, true);
    }

    private Team requireTeam(Long teamId) { return teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound); }
    private LocalDateTime now() { return LocalDateTime.now(clock); }

    private void recordActivity(UUID userId, String action, ContributionReport report) {
        activityLogs.record(userId, action, "CONTRIBUTION_REPORT", report.getId(), Map.of(),
                Map.of("teamId", report.getTeamId(), "status", report.getStatus().name(),
                        "weights", report.getSnapshot().weights()), now());
    }
}
