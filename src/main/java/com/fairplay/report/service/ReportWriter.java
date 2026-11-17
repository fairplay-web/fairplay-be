package com.fairplay.report.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.notification.NotificationEvents;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportSnapshot;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.repository.ContributionReportRepository;
import com.fairplay.report.service.ReportInputService.ClosedRounds;
import com.fairplay.space.entity.Space;
import com.fairplay.team.entity.Team;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 호출한 서비스의 권한 검사와 잠금, 트랜잭션 안에서만 상태를 확정한다. */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
class ReportWriter {
    private final ContributionReportRepository contributionReportRepository;
    private final ReportInputService reportInputService;
    private final ActivityLogService activityLogService;
    private final NotificationEvents notificationEvents;
    private final Clock clock;

    ReportWeights confirmWeights(Space space, ReportWeights requestedWeights) {
        ReportWeights weights = requestedWeights == null ? space.getReportWeights() : requestedWeights;
        if (weights == null) weights = ReportWeights.defaults();
        space.confirmReportWeights(weights, now());
        return weights;
    }

    ContributionReport create(UUID actorId, Team team, ReportWeights weights, ClosedRounds closedRounds) {
        ReportSnapshot snapshot = reportInputService.calculateSnapshot(team, weights, closedRounds);
        ContributionReport report = contributionReportRepository.saveAndFlush(new ContributionReport(team.getId(), snapshot, now()));
        recordActivity(actorId, "CONTRIBUTION_REPORT_CREATED", report);
        return report;
    }

    void publish(UUID actorId, ContributionReport report) {
        if (report.getStatus() == ReportStatus.PUBLISHED) return;
        report.publish(now());
        recordActivity(actorId, "CONTRIBUTION_REPORT_PUBLISHED", report);
        notificationEvents.reportPublished(actorId, report.getTeamId(), report.getId());
    }

    private void recordActivity(UUID actorId, String action, ContributionReport report) {
        activityLogService.record(actorId, action, "CONTRIBUTION_REPORT", report.getId(), Map.of(),
                Map.of("teamId", report.getTeamId(), "status", report.getStatus().name(),
                        "weights", report.getSnapshot().weights()), now());
    }

    private LocalDateTime now() { return LocalDateTime.now(clock); }
}
