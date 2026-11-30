package com.fairplay.report.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.report.dto.ReportResponse;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportSnapshot.MemberResult;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.repository.ContributionReportRepository;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TeamReportService {
    private final ContributionReportRepository contributionReportRepository;
    private final TeamRepository teamRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final MembershipAccess membershipAccess;
    private final ReportCalculator reportCalculator;

    public ReportResponse get(UUID userId, Long teamId) {
        Team team = requireTeam(teamId);
        boolean isManager = spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), userId, SpaceMemberRole.MANAGER);
        if (!isManager) membershipAccess.requireApprovedTeamMember(teamId, userId);
        return contributionReportRepository.findByTeamId(teamId)
                .filter(report -> isManager || report.getStatus() == ReportStatus.PUBLISHED)
                .map(report -> buildResponse(report, userId, isManager)).orElse(null);
    }

    private ReportResponse buildResponse(ContributionReport report, UUID viewerId, boolean isManager) {
        List<MemberResult> visibleMembers = report.getSnapshot().members().stream()
                .filter(member -> isManager || member.userId().equals(viewerId))
                .toList();
        return ReportResponse.from(report, visibleMembers, reportCalculator.summarizeWorkload(report.getSnapshot()));
    }

    private Team requireTeam(Long teamId) { return teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound); }
}
