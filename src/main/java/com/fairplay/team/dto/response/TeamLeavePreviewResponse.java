package com.fairplay.team.dto.response;

import com.fairplay.task.entity.TaskStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record TeamLeavePreviewResponse(BlockReason blockReason, boolean requiresNextLeader,
                                       List<EligibleMember> eligibleMembers, List<HandoffTask> handoffTasks,
                                       int completedTaskCount) {
    public enum BlockReason { MEMBERSHIP_LOCKED, LAST_MEMBER_MUST_DELETE_TEAM }

    public record EligibleMember(UUID userId, String name, TeamMemberResponse.Role role, long openTaskCount) { }

    public record HandoffTask(Long id, String title, TaskStatus status, LocalDateTime dueAt,
                              int allocationPercent, Long version) { }
}
