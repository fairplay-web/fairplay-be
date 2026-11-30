package com.fairplay.report.dto;

import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportSnapshot.EvaluationDetails;
import com.fairplay.report.entity.ReportSnapshot.MemberResult;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record ReportResponse(Long id, Long teamId, ReportStatus status, LocalDateTime cutoffAt,
                             LocalDateTime createdAt, LocalDateTime publishedAt, ReportWeights weights,
                             int evaluatedMemberCount, List<Member> members, ReportWorkloadSummary workloadSummary) {
    public record Member(UUID userId, String name, BigDecimal totalScore, EvaluationDetails details) {
        public static Member from(MemberResult member) {
            return new Member(member.userId(), member.name(), member.totalScore(), member.details());
        }
    }

    public static ReportResponse from(ContributionReport report, List<MemberResult> visibleMembers,
            ReportWorkloadSummary workloadSummary) {
        var snapshot = report.getSnapshot();
        var members = visibleMembers.stream().map(Member::from).toList();
        return new ReportResponse(report.getId(), report.getTeamId(), report.getStatus(), snapshot.cutoffAt(),
                report.getCreatedAt(), report.getPublishedAt(), snapshot.weights(), snapshot.evaluatedMemberCount(), members, workloadSummary);
    }
}
