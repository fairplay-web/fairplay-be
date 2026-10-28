package com.fairplay.report.dto;

import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import java.time.LocalDateTime;
import java.util.List;

public record SpaceReportResponse(Long spaceId, int totalTeamCount, int generatedTeamCount, int publishedTeamCount,
        ReportWeights weights, boolean weightsConfirmed,
        boolean canGenerate, List<ReportBlockReason> generationBlockReasons,
        boolean canPublish, List<ReportBlockReason> publicationBlockReasons, List<TeamReport> teams) {
    public record TeamReport(Long teamId, String teamName, Long reportId, ReportStatus reportStatus,
            LocalDateTime createdAt, LocalDateTime publishedAt,
            boolean canGenerate, List<ReportBlockReason> generationBlockReasons,
            boolean canPublish, List<ReportBlockReason> publicationBlockReasons) { }
}
