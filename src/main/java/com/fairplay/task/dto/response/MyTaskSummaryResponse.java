package com.fairplay.task.dto.response;

import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.repository.MyTaskRepository.TaskRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

public record MyTaskSummaryResponse(Long taskId, Long spaceId, String spaceName, Long teamId,
        String teamName, String title, TaskStatus status, LocalDateTime startAt, LocalDateTime dueAt,
        boolean isOverdue, int myAllocationPercent, List<String> workRestrictionReasons) {
    public static MyTaskSummaryResponse from(TaskRow row, LocalDateTime asOf) {
        List<String> workRestrictionReasons = new ArrayList<>();
        if (row.frozen()) workRestrictionReasons.add("TEAM_DELETION_IN_PROGRESS");
        if (row.workClosed()) workRestrictionReasons.add("TASK_WORK_CLOSED");
        if (row.tooSmall()) workRestrictionReasons.add("INSUFFICIENT_TEAM_MEMBERS");
        LocalDateTime dueAt = row.dueAt();
        return new MyTaskSummaryResponse(row.id(), row.spaceId(),
                row.spaceName(), row.teamId(), row.teamName(),
                row.title(), row.status(), row.startAt(), dueAt, dueAt.isBefore(asOf),
                row.allocationPercent(), List.copyOf(workRestrictionReasons));
    }
}
