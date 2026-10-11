package com.fairplay.task.service;

import com.fairplay.approval.entity.ReviewerSelectionType;
import com.fairplay.team.entity.Team;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class CompletionReviewerPolicy {
    public Optional<ReviewerSelectionType> selectionType(UUID reviewerId, Team team,
                                                        Set<UUID> approvedMemberIds, Set<UUID> assigneeIds) {
        if (reviewerId == null || !approvedMemberIds.contains(reviewerId)) return Optional.empty();
        if (!assigneeIds.contains(reviewerId)) return Optional.of(ReviewerSelectionType.NON_ASSIGNEE);
        if (!approvedMemberIds.equals(assigneeIds)) return Optional.empty();
        if (reviewerId.equals(team.getLeaderId())) return Optional.of(ReviewerSelectionType.ALL_ASSIGNED_LEADER);
        if (reviewerId.equals(team.getDeputyId())) return Optional.of(ReviewerSelectionType.ALL_ASSIGNED_DEPUTY);
        return Optional.empty();
    }
}
