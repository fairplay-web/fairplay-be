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
        if (row.getFrozen()) reasons.add("TEAM_DELETION_IN_PROGRESS");
        if (row.getWorkClosed()) reasons.add("TASK_WORK_CLOSED");
        if (row.getTooSmall()) reasons.add("INSUFFICIENT_TEAM_MEMBERS");
        LocalDateTime dueAt = row.getDueAt();
        return new MyTaskSummaryResponse(row.getId(), row.getSpaceId(),
                row.getSpaceName(), row.getTeamId(), row.getTeamName(),
                row.getTitle(), row.getStatus(), row.getStartAt(), dueAt, dueAt.isBefore(asOf),
                row.getAllocationPercent(), List.copyOf(reasons));
    }
}
