package com.fairplay.report.dto;

import com.fairplay.report.entity.ContributionReport;
import com.fairplay.space.entity.Space;
import com.fairplay.team.entity.Team;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import java.time.LocalDateTime;
import java.util.List;

public record SpaceReportResponse(Long spaceId, int totalTeamCount, int generatedTeamCount, int publishedTeamCount,
        ReportWeights weights, boolean weightsConfirmed,
        boolean canGenerate, List<ReportBlockReason> generationBlockReasons,
        boolean canPublish, List<ReportBlockReason> publicationBlockReasons, List<TeamReport> teams) {
    public static SpaceReportResponse from(Space space, ReportWeights weights, int generatedTeamCount,
            int publishedTeamCount, List<TeamReport> teams, boolean canGenerate, List<ReportBlockReason> generation,
            boolean canPublish, List<ReportBlockReason> publication) {
        return new SpaceReportResponse(space.getId(), teams.size(), generatedTeamCount, publishedTeamCount,
                weights, space.getReportWeights() != null, canGenerate, generation, canPublish, publication, teams);
    }

    public record TeamReport(Long teamId, String teamName, Long reportId, ReportStatus reportStatus,
            LocalDateTime createdAt, LocalDateTime publishedAt,
            boolean canGenerate, List<ReportBlockReason> generationBlockReasons,
            boolean canPublish, List<ReportBlockReason> publicationBlockReasons) {
        public static TeamReport from(Team team, ContributionReport report, boolean canGenerate,
                List<ReportBlockReason> generation, boolean canPublish, List<ReportBlockReason> publication) {
            return new TeamReport(team.getId(), team.getName(), report == null ? null : report.getId(),
                    report == null ? null : report.getStatus(), report == null ? null : report.getCreatedAt(),
                    report == null ? null : report.getPublishedAt(), canGenerate, generation, canPublish, publication);
        }
    }
}
