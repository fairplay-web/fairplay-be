package com.fairplay.dashboard.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.dashboard.dto.MemberTaskContributionResponse;
import com.fairplay.dashboard.repository.MemberContributionRepository;
import com.fairplay.dashboard.repository.MemberContributionRepository.AssignedTask;
import com.fairplay.dashboard.repository.MemberContributionRepository.LinkedDeliverable;
import com.fairplay.task.dto.response.TaskDetailResponse.DeliverableSummary;
import com.fairplay.task.entity.Task;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MemberContributionService {
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final MembershipAccess membershipAccess;
    private final MemberContributionRepository memberContributionRepository;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<MemberTaskContributionResponse> getContributions(UUID managerId, Long teamId, UUID memberId) {
        Long spaceId = teamRepository.findSpaceIdById(teamId).orElseThrow(TeamException::teamNotFound);
        membershipAccess.requireSpaceManager(spaceId, managerId);
        if (!teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(teamId, memberId, TeamMembershipStatus.APPROVED)) {
            throw TeamException.teamMemberNotFound();
        }

        List<AssignedTask> tasks = memberContributionRepository.findAssignedTasks(teamId, memberId);
        if (tasks.isEmpty()) return List.of();
        Map<Long, List<DeliverableSummary>> summariesByTaskId = memberContributionRepository
                .findLinkedDeliverables(teamId, tasks.stream().map(AssignedTask::getTaskId).toList()).stream()
                .collect(Collectors.groupingBy(LinkedDeliverable::getTaskId,
                        Collectors.mapping(deliverable -> new DeliverableSummary(deliverable.getId(), deliverable.getTitle(),
                                deliverable.getType().name(), deliverable.getVersion()), Collectors.toList())));
        return tasks.stream().map(task -> new MemberTaskContributionResponse(task.getTaskId(), task.getTitle(),
                task.getStatus(), task.getWeight(), Task.estimatedMinutesFromWeight(task.getWeight()),
                task.getStartAt(), task.getDueAt(), task.getAllocationPercent(), task.getContributionDescription(),
                task.getContributionUpdatedAt(), task.getTaskVersion(), summariesByTaskId.getOrDefault(task.getTaskId(), List.of())))
                .toList();
    }
}
