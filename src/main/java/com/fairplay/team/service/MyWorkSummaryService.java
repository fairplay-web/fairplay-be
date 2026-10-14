package com.fairplay.team.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.dto.response.MyWorkSummaryResponse;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MyWorkSummaryService {
    private final TeamRepository teamRepository;
    private final MembershipAccess membershipAccess;
    private final TaskRepository taskRepository;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MyWorkSummaryResponse getMyWorkSummary(UUID userId, Long teamId) {
        if (!teamRepository.existsById(teamId)) throw TeamException.teamNotFound();
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        OffsetDateTime asOf = OffsetDateTime.now(clock);
        var totals = taskRepository.summarizeMyWork(teamId, userId, asOf);
        return new MyWorkSummaryResponse(teamId, asOf,
                totals.getTeamTotalWeight(), totals.getTeamDoneWeight(), totals.getMyAssignedWeight(), totals.getMyDoneWeight(),
                percentage(totals.getTeamDoneWeight(), totals.getTeamTotalWeight()),
                percentage(totals.getMyAssignedWeight(), totals.getTeamTotalWeight()),
                percentage(totals.getMyDoneWeight(), totals.getTeamTotalWeight()),
                percentage(totals.getMyDoneWeight(), totals.getMyAssignedWeight()),
                totals.getMyPendingApprovalCount(), totals.getMyOverdueTaskCount());
    }

    private BigDecimal percentage(BigDecimal partWeight, BigDecimal totalWeight) {
        if (totalWeight.signum() == 0) return null;
        return partWeight.multiply(BigDecimal.valueOf(100)).divide(totalWeight, 2, RoundingMode.HALF_UP);
    }
}
