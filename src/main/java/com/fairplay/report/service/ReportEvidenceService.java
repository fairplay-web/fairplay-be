package com.fairplay.report.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.report.dto.ReportEvidenceResponse;
import com.fairplay.report.dto.ReportEvidenceResponse.CurrentTask;
import com.fairplay.report.dto.ReportEvidenceResponse.Material;
import com.fairplay.report.dto.ReportEvidenceResponse.TaskEvidence;
import com.fairplay.report.dto.ReportEvidenceResponse.WorkSummary;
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
    private final TeamRepository teams;
    private final SpaceMembershipRepository spaceMembers;
    private final MembershipAccess access;
    private final ContributionReportRepository reports;
    private final TaskRepository tasks;
    private final TaskAssignmentRepository assignments;
    private final DeliverableRepository deliverables;

    public ReportEvidenceResponse get(UUID viewerId, Long teamId, UUID requestedUserId) {
        var team = teams.findById(teamId).orElseThrow(TeamException::teamNotFound);
        boolean isManager = spaceMembers.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), viewerId, SpaceMemberRole.MANAGER);
        UUID targetId = requestedUserId == null ? viewerId : requestedUserId;
        if (!isManager) {
            access.requireApprovedTeamMember(teamId, viewerId);
            if (!viewerId.equals(targetId)) throw ApiException.forbidden();
        }
        var report = reports.findByTeamId(teamId)
                .filter(candidate -> isManager || candidate.getStatus() == ReportStatus.PUBLISHED)
                .orElseThrow(ReportException::notFound);
        var snapshot = report.getSnapshot();
        var member = snapshot.members().stream().filter(candidate -> candidate.userId().equals(targetId))
                .findFirst().orElseThrow(ReportException::memberNotFound);
        var includedTasks = snapshot.tasks().stream().filter(task -> task.assignments().stream()
                .anyMatch(assignment -> assignment.userId().equals(targetId))).toList();
        List<Long> taskIds = includedTasks.stream().map(task -> task.taskId()).toList();
        Map<Long, Task> currentTasks = tasks.findAllById(taskIds).stream()
                .filter(task -> teamId.equals(task.getTeamId())).collect(Collectors.toMap(Task::getId, Function.identity()));
        Map<Long, TaskAssignment> currentAssignments = assignments.findByTaskIdInOrderByIdAsc(taskIds).stream()
                .filter(assignment -> targetId.equals(assignment.getUserId()))
                .collect(Collectors.toMap(TaskAssignment::getTaskId, Function.identity()));
        var materials = taskIds.isEmpty() ? Map.<Long, List<DeliverableRepository.ReportMaterial>>of()
                : deliverables.findReportMaterials(teamId, taskIds).stream()
                        .collect(Collectors.groupingBy(DeliverableRepository.ReportMaterial::getTaskId));
        var evidence = includedTasks.stream().map(task -> {
            int allocation = task.assignments().stream().filter(assignment -> targetId.equals(assignment.userId()))
                    .findFirst().orElseThrow().allocationPercent();
            Task currentTask = currentTasks.get(task.taskId());
            TaskAssignment currentAssignment = currentAssignments.get(task.taskId());
            CurrentTask current = currentTask == null
                    ? new CurrentTask("MISSING", null, null, null, null, List.of())
                    : new CurrentTask("AVAILABLE", currentTask.getTitle(),
                            currentAssignment == null ? null : currentAssignment.getContributionDescription(),
                            currentTask.getVersion(), currentTask.getUpdatedAt(),
                            materials.getOrDefault(task.taskId(), List.of()).stream().map(material -> new Material(
                                    material.getId(), material.getTitle(), material.getType(), material.getVersion(), material.getUpdatedAt())).toList());
            return new TaskEvidence(task.taskId(), task.weight(), allocation,
                    workUnits(BigInteger.valueOf(task.weight()).multiply(BigInteger.valueOf(allocation))), task.completedAt(), current);
        }).toList();
        BigInteger teamUnits = snapshot.members().stream().map(result -> result.completedWorkUnits()).reduce(BigInteger.ZERO, BigInteger::add);
        var details = member.details();
        var summary = new WorkSummary(workUnits(member.completedWorkUnits()), workUnits(teamUnits),
                details.taskRatioPercent(), snapshot.weights().taskPercent(), details.taskContributionPercent());
        return new ReportEvidenceResponse(report.getId(), teamId, targetId, member.name(), report.getStatus(),
                snapshot.cutoffAt(), report.getCreatedAt(), report.getPublishedAt(), snapshot.weights(), details, summary, evidence);
    }

    // Stored totals use integer percentage points; expose weight × allocation/100
    // consistently for both each task and member/team totals.
    private BigDecimal workUnits(BigInteger storedUnits) { return new BigDecimal(storedUnits, 2); }
}
