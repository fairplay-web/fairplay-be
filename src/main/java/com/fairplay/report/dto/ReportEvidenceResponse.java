package com.fairplay.report.dto;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.repository.DeliverableRepository.ReportMaterial;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportSnapshot;
import com.fairplay.report.entity.ReportSnapshot.CompletedTask;
import com.fairplay.report.entity.ReportSnapshot.MemberResult;
import com.fairplay.report.entity.ReportSnapshot.EvaluationDetails;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record ReportEvidenceResponse(Long reportId, Long teamId, UUID userId, String memberName,
        ReportStatus status, LocalDateTime cutoffAt, LocalDateTime createdAt, LocalDateTime publishedAt,
        ReportWeights weights, int evaluatedMemberCount, BigDecimal totalScore, EvaluationDetails details,
        WorkSummary workSummary, List<TaskEvidence> tasks) {
    public static ReportEvidenceResponse from(ContributionReport report, Long teamId, UUID targetId,
            MemberResult member, WorkSummary workSummary, List<TaskEvidence> tasks) {
        ReportSnapshot snapshot = report.getSnapshot();
        return new ReportEvidenceResponse(report.getId(), teamId, targetId, member.name(), report.getStatus(),
                snapshot.cutoffAt(), report.getCreatedAt(), report.getPublishedAt(), snapshot.weights(),
                snapshot.evaluatedMemberCount(), member.totalScore(), member.details(), workSummary, tasks);
    }

    public record WorkSummary(BigDecimal memberUnits, BigDecimal teamUnits, BigDecimal taskRatioPercent,
                              BigDecimal taskScore, int taskWeightPercent, BigDecimal taskWeightedScore) { }
    public record TaskEvidence(Long taskId, int weightAtCutoff, int allocationAtCutoff,
            BigDecimal assignedUnits, LocalDateTime completedAt, CurrentTask current) {
        public static TaskEvidence from(CompletedTask task, int allocation, BigDecimal assignedUnits, CurrentTask current) {
            return new TaskEvidence(task.taskId(), task.weight(), allocation, assignedUnits, task.completedAt(), current);
        }
    }
    public record CurrentTask(String availability, String title, String contributionDescription,
                              Long version, LocalDateTime updatedAt, List<Material> materials) {
        public static CurrentTask missing() {
            return new CurrentTask("MISSING", null, null, null, null, List.of());
        }

        public static CurrentTask from(Task task, TaskAssignment assignment, List<Material> materials) {
            return new CurrentTask("AVAILABLE", task.getTitle(), assignment == null ? null : assignment.getContributionDescription(),
                    task.getVersion(), task.getUpdatedAt(), materials);
        }
    }
    public record Material(Long id, String title, DeliverableType type, Long version, LocalDateTime updatedAt) {
        public static Material from(ReportMaterial material) {
            return new Material(material.getId(), material.getTitle(), material.getType(),
                    material.getVersion(), material.getUpdatedAt());
        }
    }
}
