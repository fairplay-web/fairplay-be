package com.fairplay.task.service;

import com.fairplay.task.dto.response.MyTaskSummaryResponse;
import com.fairplay.task.repository.MyTaskRepository.TaskRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

final class MyTaskSummaryMapper {
    private MyTaskSummaryMapper() {}

    static MyTaskSummaryResponse toResponse(TaskRow row, LocalDateTime asOf) {
        var reasons = new ArrayList<String>();
        if (row.frozen()) reasons.add("TEAM_DELETION_IN_PROGRESS");
        if (row.workClosed()) reasons.add("TASK_WORK_CLOSED");
        if (row.tooSmall()) reasons.add("INSUFFICIENT_TEAM_MEMBERS");
        LocalDateTime dueAt = row.dueAt();
        return new MyTaskSummaryResponse(row.id(), row.spaceId(),
                row.spaceName(), row.teamId(), row.teamName(),
                row.title(), row.status(), row.startAt(), dueAt, dueAt.isBefore(asOf),
                row.allocationPercent(), List.copyOf(reasons));
    }
}
