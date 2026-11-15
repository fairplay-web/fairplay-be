package com.fairplay.report.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.repository.DeliverableRepository.ReportMaterial;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.report.dto.ReportEvidenceResponse.CurrentTask;
import com.fairplay.report.dto.ReportEvidenceResponse.Material;
import com.fairplay.report.dto.ReportEvidenceResponse.TaskEvidence;
import com.fairplay.report.dto.ReportEvidenceResponse.WorkSummary;
import com.fairplay.report.dto.ReportEvidenceResponse;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportSnapshot.CompletedTask;
import com.fairplay.report.entity.ReportSnapshot.MemberResult;
import com.fairplay.report.entity.ReportSnapshot;
import com.fairplay.report.entity.ReportStatus;
import com.fairplay.report.exception.ReportException;
import com.fairplay.report.repository.ContributionReportRepository;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReportEvidenceService {
    private final TeamRepository teamRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final MembershipAccess membershipAccess;
    private final ContributionReportRepository contributionReportRepository;
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final DeliverableRepository deliverableRepository;

    private record CurrentEvidence(Map<Long, Task> tasksById, Map<Long, TaskAssignment> assignmentsByTaskId,
                                   Map<Long, List<ReportMaterial>> materialsByTaskId) { }

    public ReportEvidenceResponse get(UUID viewerId, Long teamId, UUID requestedUserId) {
        UUID targetId = requestedUserId == null ? viewerId : requestedUserId;
        ContributionReport report = requireVisibleReport(viewerId, teamId, targetId);
        ReportSnapshot snapshot = report.getSnapshot();
        MemberResult member = snapshot.members().stream().filter(candidate -> candidate.userId().equals(targetId))
                .findFirst().orElseThrow(ReportException::memberNotFound);
        List<CompletedTask> includedTasks = snapshot.tasks().stream().filter(task -> task.assignments().stream()
                .anyMatch(assignment -> assignment.userId().equals(targetId))).toList();
        CurrentEvidence current = loadCurrentEvidence(teamId, targetId, includedTasks);
        List<TaskEvidence> evidence = includedTasks.stream().map(task -> buildTaskEvidence(task, targetId, current)).toList();
        return new ReportEvidenceResponse(report.getId(), teamId, targetId, member.name(), report.getStatus(),
                snapshot.cutoffAt(), report.getCreatedAt(), report.getPublishedAt(), snapshot.weights(), snapshot.evaluatedMemberCount(), member.totalScore(), member.details(),
                buildWorkSummary(snapshot, member), evidence);
    }

    private ContributionReport requireVisibleReport(UUID viewerId, Long teamId, UUID targetId) {
        var team = teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
        boolean isManager = spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), viewerId, SpaceMemberRole.MANAGER);
        if (!isManager) {
            membershipAccess.requireApprovedTeamMember(teamId, viewerId);
            if (!viewerId.equals(targetId)) throw ApiException.forbidden();
        }
        return contributionReportRepository.findByTeamId(teamId)
                .filter(candidate -> isManager || candidate.getStatus() == ReportStatus.PUBLISHED)
                .orElseThrow(ReportException::notFound);
    }

    private CurrentEvidence loadCurrentEvidence(Long teamId, UUID targetId, List<CompletedTask> includedTasks) {
        List<Long> taskIds = includedTasks.stream().map(CompletedTask::taskId).toList();
        Map<Long, Task> tasksById = taskRepository.findAllById(taskIds).stream()
                .filter(task -> teamId.equals(task.getTeamId())).collect(Collectors.toMap(Task::getId, Function.identity()));
        Map<Long, TaskAssignment> assignmentsByTaskId = taskAssignmentRepository.findByTaskIdInOrderByIdAsc(taskIds).stream()
                .filter(assignment -> targetId.equals(assignment.getUserId()))
                .collect(Collectors.toMap(TaskAssignment::getTaskId, Function.identity()));
        Map<Long, List<ReportMaterial>> materialsByTaskId = taskIds.isEmpty() ? Map.of()
                : deliverableRepository.findReportMaterials(teamId, taskIds).stream()
                        .collect(Collectors.groupingBy(ReportMaterial::getTaskId));
        return new CurrentEvidence(tasksById, assignmentsByTaskId, materialsByTaskId);
    }

    private TaskEvidence buildTaskEvidence(CompletedTask task, UUID targetId, CurrentEvidence current) {
        int allocation = task.assignments().stream().filter(assignment -> targetId.equals(assignment.userId()))
                .findFirst().orElseThrow().allocationPercent();
        BigInteger assignedUnits = BigInteger.valueOf(task.weight()).multiply(BigInteger.valueOf(allocation));
        return new TaskEvidence(task.taskId(), task.weight(), allocation, workUnits(assignedUnits), task.completedAt(),
                buildCurrentTask(task.taskId(), current));
    }

    private CurrentTask buildCurrentTask(Long taskId, CurrentEvidence current) {
        Task task = current.tasksById().get(taskId);
        if (task == null) return new CurrentTask("MISSING", null, null, null, null, List.of());
        TaskAssignment assignment = current.assignmentsByTaskId().get(taskId);
        List<Material> materials = current.materialsByTaskId().getOrDefault(taskId, List.of()).stream()
                .map(material -> new Material(material.getId(), material.getTitle(), material.getType(),
                        material.getVersion(), material.getUpdatedAt())).toList();
        return new CurrentTask("AVAILABLE", task.getTitle(), assignment == null ? null : assignment.getContributionDescription(),
                task.getVersion(), task.getUpdatedAt(), materials);
    }

    private WorkSummary buildWorkSummary(ReportSnapshot snapshot, MemberResult member) {
        BigInteger teamUnits = ReportSnapshot.totalCompletedWorkUnits(snapshot.tasks());
        return new WorkSummary(workUnits(member.completedWorkUnits()), workUnits(teamUnits), member.details().taskRatioPercent(),
                member.details().taskScore(), snapshot.weights().taskPercent(), member.details().taskWeightedScore());
    }

    // 저장된 정수 단위를 작업별·팀 합계 모두 weight × allocation/100 단위로 반환한다.
    private BigDecimal workUnits(BigInteger storedUnits) { return new BigDecimal(storedUnits, 2); }
}
