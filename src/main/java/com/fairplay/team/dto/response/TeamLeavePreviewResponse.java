package com.fairplay.team.dto.response;

import com.fairplay.task.entity.TaskStatus;
import java.util.List;

public record TeamLeavePreviewResponse(BlockReason blockReason, boolean requiresNextLeader,
                                       List<TeamMemberResponse> eligibleMembers, List<HandoffTask> handoffTasks,
                                       int completedTaskCount) {
    public enum BlockReason { MEMBERSHIP_LOCKED, LAST_MEMBER_MUST_DELETE_TEAM, TEAM_LEAVE_HAS_DEPENDENCIES }

    public record HandoffTask(Long id, String title, TaskStatus status) { }
}
