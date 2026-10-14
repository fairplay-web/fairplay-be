package com.fairplay.dashboard.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.dashboard.dto.ManagerDashboardResponse;
import com.fairplay.dashboard.dto.ManagerMemberOverview;
import com.fairplay.dashboard.dto.ManagerTeamOverview;
import com.fairplay.dashboard.dto.RoundSubmissionAggregate;
import com.fairplay.dashboard.dto.RoundSubmissionAggregate.TeamSubmissionAggregate;
import com.fairplay.dashboard.repository.ManagerDashboardRepository;
import com.fairplay.dashboard.repository.ManagerDashboardRepository.MemberTotals;
import com.fairplay.dashboard.repository.ManagerDashboardRepository.RoundTeamTotals;
import com.fairplay.dashboard.repository.ManagerDashboardRepository.SpaceTotals;
import com.fairplay.dashboard.repository.ManagerDashboardRepository.TeamTotals;
import com.fairplay.space.entity.Space;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ManagerDashboardService {
    private final SpaceRepository spaceRepository;
    private final TeamRepository teamRepository;
    private final MembershipAccess membershipAccess;
    private final ManagerDashboardRepository dashboardRepository;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ManagerDashboardResponse getDashboard(UUID userId, Long spaceId, Long selectedTeamId) {
        OffsetDateTime asOf = OffsetDateTime.now(clock);
        Space space = spaceRepository.findById(spaceId).orElseThrow(SpaceException::spaceNotFound);
        membershipAccess.requireSpaceManager(spaceId, userId);
        if (selectedTeamId != null) {
            Long teamSpaceId = teamRepository.findSpaceIdById(selectedTeamId).orElseThrow(TeamException::teamNotFound);
            if (!spaceId.equals(teamSpaceId)) throw ApiException.forbidden();
        }

        SpaceTotals spaceTotals = dashboardRepository.summarizeSpace(spaceId);
        List<ManagerMemberOverview> members = selectedTeamId == null ? null
                : dashboardRepository.summarizeMembers(selectedTeamId, asOf).stream().map(this::memberOverview).toList();
        List<ManagerTeamOverview> teams = dashboardRepository.summarizeTeams(spaceId, selectedTeamId, asOf,
                asOf.minusHours(48)).stream().map(totals -> teamOverview(totals, members)).toList();
        return new ManagerDashboardResponse(spaceId, space.getName(), selectedTeamId, asOf,
                spaceTotals.getTotalTeamCount(), spaceTotals.getUnassignedCount(),
                teams.stream().mapToInt(ManagerTeamOverview::pendingApplications).sum(),
                teams.stream().mapToInt(ManagerTeamOverview::overdueTaskCount).sum(),
                teams.stream().mapToInt(ManagerTeamOverview::staleTaskCount).sum(),
                teams.stream().mapToInt(ManagerTeamOverview::pendingApprovalCount).sum(), teams,
                roundSubmissions(spaceId, selectedTeamId, asOf));
    }

    private ManagerTeamOverview teamOverview(TeamTotals totals, List<ManagerMemberOverview> members) {
        BigDecimal completionRate = totals.getTotalWeight().signum() == 0 ? null
                : totals.getDoneWeight().multiply(BigDecimal.valueOf(100))
                    .divide(totals.getTotalWeight(), 2, RoundingMode.HALF_UP);
        return new ManagerTeamOverview(totals.getTeamId(), totals.getTeamName(), totals.getLeaderId(),
                totals.getLeaderName(), totals.getApprovedMemberCount(), totals.getApprovedMemberCount() >= 2,
                totals.getPendingApplications(), totals.getTotalTaskCount(), totals.getTodoTaskCount(),
                totals.getInProgressTaskCount(), totals.getPendingApprovalCount(), totals.getDoneTaskCount(),
                completionRate, totals.getOverdueTaskCount(), totals.getStaleTaskCount(), totals.getDeliverableCount(),
                totals.getReportId(), totals.getReportStatus(), members);
    }

    private ManagerMemberOverview memberOverview(MemberTotals totals) {
        return new ManagerMemberOverview(totals.getUserId(), totals.getName(), totals.getAssignedTaskCount(),
                totals.getTodoTaskCount(), totals.getInProgressTaskCount(), totals.getPendingApprovalCount(),
                totals.getDoneTaskCount(), totals.getOverdueTaskCount(),
                totals.getApprovedWorkWeight().setScale(2, RoundingMode.HALF_UP),
                totals.getMissingContributionDescriptionCount());
    }

    private List<RoundSubmissionAggregate> roundSubmissions(Long spaceId, Long selectedTeamId, OffsetDateTime asOf) {
        Map<Long, List<RoundTeamTotals>> rounds = new LinkedHashMap<>();
        for (RoundTeamTotals totals : dashboardRepository.summarizeRoundSubmissions(spaceId, selectedTeamId, asOf)) {
            rounds.computeIfAbsent(totals.getRoundId(), ignored -> new ArrayList<>()).add(totals);
        }
        return rounds.values().stream().map(this::roundSubmission).toList();
    }

    private RoundSubmissionAggregate roundSubmission(List<RoundTeamTotals> totals) {
        RoundTeamTotals round = totals.get(0);
        List<TeamSubmissionAggregate> teams = totals.stream().filter(team -> team.getTeamId() != null)
                .map(team -> new TeamSubmissionAggregate(team.getTeamId(), team.getRequiredCount(),
                        team.getSubmittedCount(), team.getRequiredCount() - team.getSubmittedCount())).toList();
        int requiredCount = teams.stream().mapToInt(TeamSubmissionAggregate::requiredCount).sum();
        int submittedCount = teams.stream().mapToInt(TeamSubmissionAggregate::submittedCount).sum();
        return new RoundSubmissionAggregate(round.getRoundId(), round.getType(), round.getStatus(),
                requiredCount, submittedCount, requiredCount - submittedCount, teams);
    }
}
