package com.fairplay.task.dto.response;

import com.fairplay.task.entity.TaskAssignment;
import java.util.UUID;

public record TaskAssigneeResponse(UUID userId, int allocationPercent) {

    public static TaskAssigneeResponse from(TaskAssignment assignment) {
        return new TaskAssigneeResponse(assignment.getUserId(), assignment.getAllocationPercent());
    }
}
