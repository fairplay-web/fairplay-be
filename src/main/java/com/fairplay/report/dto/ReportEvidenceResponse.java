package com.fairplay.report.dto;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.report.entity.ReportSnapshot.ContributionDetails;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record ReportEvidenceResponse(Long reportId, Long teamId, UUID userId, String memberName,
        ReportStatus status, LocalDateTime cutoffAt, LocalDateTime createdAt, LocalDateTime publishedAt,
        ReportWeights weights, ContributionDetails details, WorkSummary workSummary, List<TaskEvidence> tasks) {
    public record WorkSummary(BigDecimal memberUnits, BigDecimal teamUnits, BigDecimal taskRatioPercent,
                              int taskWeightPercent, BigDecimal taskContributionPercent) { }
    public record TaskEvidence(Long taskId, int weightAtCutoff, int allocationAtCutoff,
            BigDecimal assignedUnits, LocalDateTime completedAt, CurrentTask current) { }
    public record CurrentTask(String availability, String title, String contributionDescription,
                              Long version, LocalDateTime updatedAt, List<Material> materials) { }
    public record Material(Long id, String title, DeliverableType type, Long version, LocalDateTime updatedAt) { }
}
