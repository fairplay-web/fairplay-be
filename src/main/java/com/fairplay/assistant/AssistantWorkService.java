package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.assistant.AssistantWorkRepository.MemberWorkload;
import com.fairplay.assistant.AssistantWorkResponse.Filter;
import com.fairplay.assistant.AssistantWorkResponse.Member;
import com.fairplay.assistant.AssistantWorkResponse.Workloads;
import com.fairplay.common.api.ApiException;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class AssistantWorkService {
    private final AssistantAccess access;
    private final AssistantWorkRepository repository;
    private final TeamMembershipRepository members;
    private final Clock clock;

    public AssistantWorkResponse tasks(UUID userId, long spaceId, View view, Scope requestedScope, Long teamId,
                                       Filter filter, UUID assigneeId, int page, int size) {
        var context = access.resolveAuthorizedContext(userId, spaceId, view, requestedScope, teamId);
        if (filter == null || page < 0 || size < 1 || size > 100) throw ApiException.invalidRequest();
        if (context.view() == View.MEMBER && requestedScope == Scope.SPACE) throw ApiException.invalidRequest();
        validateAssignee(context, assigneeId);

        LocalDateTime asOf = LocalDateTime.now(clock);
        if (context.view() == View.MEMBER && context.teamId() == null) {
            return new AssistantWorkResponse(asOf, context.view(), Scope.MY, null, 0, List.of());
        }
        return repository.listTasks(context, filter, assigneeId, asOf, page, size);
    }

    public Workloads workloads(UUID userId, long spaceId, View view, long teamId) {
        access.resolveAuthorizedContext(userId, spaceId, view, Scope.TEAM, teamId);
        var workloads = repository.findMemberWorkloads(teamId);
        BigDecimal teamRemainingWorkload = workloads.stream()
                .map(MemberWorkload::remainingWorkload).reduce(BigDecimal.ZERO, BigDecimal::add);
        var membersWithPercentages = workloads.stream()
                .map(member -> new Member(member.userId(), member.name(), member.remainingWorkload(),
                        percentageOfTotal(member.remainingWorkload(), teamRemainingWorkload), member.incompleteTaskCount()))
                .toList();
        return new Workloads(teamId, LocalDateTime.now(clock), teamRemainingWorkload, membersWithPercentages);
    }

    private void validateAssignee(AssistantContext context, UUID assigneeId) {
        if (assigneeId == null) return;
        if (context.scope() != Scope.TEAM
                || !members.existsByTeamIdAndUserIdAndStatus(context.teamId(), assigneeId, TeamMembershipStatus.APPROVED)) {
            throw ApiException.invalidRequest();
        }
    }

    private BigDecimal percentageOfTotal(BigDecimal remainingWorkload, BigDecimal teamRemainingWorkload) {
        if (teamRemainingWorkload.signum() == 0) return null;
        return remainingWorkload.multiply(BigDecimal.valueOf(100))
                .divide(teamRemainingWorkload, 2, RoundingMode.HALF_UP);
    }
}
