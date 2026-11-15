package com.fairplay.briefing.service;

import com.fairplay.briefing.dto.BriefingEventType;
import com.fairplay.briefing.repository.BriefingEventRepository;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.taskcomment.entity.TaskComment;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class BriefingEvents {
    private final BriefingEventRepository briefingEventRepository;

    public void recordTaskCreated(UUID actorId, Task task, Map<UUID, Integer> assignments) {
        briefingEventRepository.insert(
                actorId,
                task.getTeamId(),
                "TASK",
                task.getId(),
                task.getTitle(),
                BriefingEventType.TASK_CREATED,
                null,
                task.getCreatedAt(),
                Map.of("assigneeIds", assignments.keySet()));
    }

    public void recordTaskStatusChanged(
            UUID actorId, Task task, TaskStatus previousStatus, LocalDateTime occurredAt) {
        if (task.getStatus() == previousStatus) return;
        BriefingEventType eventType =
                switch (task.getStatus()) {
                    case DONE -> BriefingEventType.TASK_COMPLETED;
                    case REVISING -> BriefingEventType.TASK_REVISING;
                    default -> BriefingEventType.TASK_STATUS_CHANGED;
                };
        briefingEventRepository.insert(
                actorId,
                task.getTeamId(),
                "TASK",
                task.getId(),
                task.getTitle(),
                eventType,
                null,
                occurredAt,
                Map.of("previousStatus", previousStatus, "status", task.getStatus()));
    }

    public void recordTaskDueChanged(
            UUID actorId, Task task, LocalDateTime previousDueAt, LocalDateTime occurredAt) {
        if (previousDueAt.equals(task.getDueAt())) return;
        briefingEventRepository.insert(
                actorId,
                task.getTeamId(),
                "TASK",
                task.getId(),
                task.getTitle(),
                BriefingEventType.TASK_DUE_CHANGED,
                null,
                occurredAt,
                Map.of("previousDueAt", previousDueAt, "dueAt", task.getDueAt()));
    }

    public void recordTaskAssigneesChanged(
            UUID actorId,
            Task task,
            Map<UUID, Integer> previousAllocations,
            Map<UUID, Integer> currentAllocations,
            LocalDateTime occurredAt) {
        if (previousAllocations.equals(currentAllocations)) return;
        briefingEventRepository.insert(
                actorId,
                task.getTeamId(),
                "TASK",
                task.getId(),
                task.getTitle(),
                BriefingEventType.TASK_ASSIGNEES_CHANGED,
                null,
                occurredAt,
                Map.of(
                        "previousAssigneeIds",
                        previousAllocations.keySet(),
                        "assigneeIds",
                        currentAllocations.keySet(),
                        "previousAllocations",
                        previousAllocations,
                        "allocations",
                        currentAllocations));
    }

    public void recordCommentAdded(Task task, TaskComment comment) {
        briefingEventRepository.insert(
                comment.getAuthorId(),
                task.getTeamId(),
                "TASK",
                task.getId(),
                task.getTitle(),
                BriefingEventType.TASK_COMMENT_CREATED,
                comment.getId(),
                comment.getCreatedAt(),
                Map.of());
    }

    public void recordDeliverableCreated(UUID actorId, Deliverable deliverable) {
        recordDeliverableChange(
                actorId,
                deliverable,
                BriefingEventType.DELIVERABLE_CREATED,
                deliverable.getCreatedAt());
    }

    public void recordDeliverableUpdated(UUID actorId, Deliverable deliverable) {
        recordDeliverableChange(
                actorId,
                deliverable,
                BriefingEventType.DELIVERABLE_UPDATED,
                deliverable.getUpdatedAt());
    }

    private void recordDeliverableChange(
            UUID actorId,
            Deliverable deliverable,
            BriefingEventType type,
            LocalDateTime occurredAt) {
        briefingEventRepository.insert(
                actorId,
                deliverable.getTeamId(),
                "DELIVERABLE",
                deliverable.getId(),
                deliverable.getTitle(),
                type,
                null,
                occurredAt,
                Map.of());
    }
}
