package com.fairplay.report.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportSnapshot.ContributionDetails;
import com.fairplay.report.entity.ReportStatus;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ReportResponse(Long id, Long teamId, ReportStatus status, OffsetDateTime cutoffAt,
                             BigDecimal totalPercent, OffsetDateTime createdAt, OffsetDateTime publishedAt,
                             List<Member> members, ContributionDetails myDetails) {
    public record Member(UUID userId, String name, BigDecimal contributionPercent,
                         @JsonInclude(JsonInclude.Include.NON_NULL) ContributionDetails details) { }

    public static ReportResponse from(ContributionReport report, UUID viewerId, boolean isManager) {
        var snapshot = report.getSnapshot();
        var members = snapshot.members().stream()
                .map(member -> new Member(member.userId(), member.name(), member.contributionPercent(),
                        isManager ? member.details() : null)).toList();
        var myDetails = snapshot.members().stream().filter(member -> member.userId().equals(viewerId))
                .map(member -> member.details()).findFirst().orElse(null);
        return new ReportResponse(report.getId(), report.getTeamId(), report.getStatus(), snapshot.cutoffAt(),
                new BigDecimal("100.0"), report.getCreatedAt(), report.getPublishedAt(), members, myDetails);
    }
}
