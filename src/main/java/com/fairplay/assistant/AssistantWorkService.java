package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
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
        var context = access.resolve(userId, spaceId, view, requestedScope, teamId);
        if (context.view() == View.MEMBER && context.teamId() == null && requestedScope == null) {
            context = new AssistantContext(userId, spaceId, View.MEMBER, Scope.MY, null);
        }
        if (filter == null || page < 0 || size < 1 || size > 100) throw ApiException.invalidRequest();
        if (context.view() == View.MEMBER && context.scope() == Scope.SPACE) throw ApiException.invalidRequest();
        if (assigneeId != null) {
            if (context.scope() != Scope.TEAM) throw ApiException.invalidRequest();
            if (!members.existsByTeamIdAndUserIdAndStatus(context.teamId(), assigneeId, TeamMembershipStatus.APPROVED)) {
                throw ApiException.invalidRequest();
            }
        }
        return repository.list(context, filter, assigneeId, LocalDateTime.now(clock), page, size);
    }

    public Workloads workloads(UUID userId, long spaceId, View view, long teamId) {
        access.resolve(userId, spaceId, view, Scope.TEAM, teamId);
        var rows = repository.workloads(teamId);
        BigDecimal total = rows.stream().map(Member::remainingWorkload).reduce(BigDecimal.ZERO, BigDecimal::add);
        var result = rows.stream().map(member -> new Member(member.userId(), member.name(), member.remainingWorkload(),
                total.signum() == 0 ? null : member.remainingWorkload().multiply(BigDecimal.valueOf(100))
                        .divide(total, 2, RoundingMode.HALF_UP), member.incompleteTaskCount())).toList();
        return new Workloads(teamId, LocalDateTime.now(clock), total, result);
    }
}
