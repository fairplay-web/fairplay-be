package com.fairplay.assistant;

import com.fairplay.announcement.entity.Announcement;
import com.fairplay.assistant.AssistantEventRepository.ChangeType;
import com.fairplay.assistant.AssistantEventRepository.TargetType;
import com.fairplay.assistant.AssistantEventRepository.TeamChange;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.taskcomment.entity.TaskComment;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class AssistantEvents {
    private final AssistantEventRepository repository;

    public void recordTaskCreated(UUID actorId, Task task) {
        repository.insertTeamChange(new TeamChange(actorId, task.getTeamId(), TargetType.TASK, task.getId(),
                task.getTitle(), ChangeType.CREATED, task.getCreatedAt(), null, null, null));
    }

    public void recordTaskStatusChanged(UUID actorId, Task task, TaskStatus previousStatus, LocalDateTime occurredAt) {
        if (task.getStatus() == previousStatus) return;
        repository.insertTeamChange(new TeamChange(actorId, task.getTeamId(), TargetType.TASK, task.getId(),
                task.getTitle(), ChangeType.STATUS_CHANGED, occurredAt, previousStatus, task.getStatus(), null));
    }

    public void recordCommentAdded(Task task, TaskComment comment) {
        repository.insertTeamChange(new TeamChange(comment.getAuthorId(), task.getTeamId(), TargetType.TASK,
                task.getId(), task.getTitle(), ChangeType.COMMENT_ADDED, comment.getCreatedAt(),
                null, null, comment.getId()));
    }

    public void recordDeliverableCreated(UUID actorId, Deliverable deliverable) {
        recordDeliverableChange(actorId, deliverable, ChangeType.CREATED, deliverable.getCreatedAt());
    }

    public void recordDeliverableUpdated(UUID actorId, Deliverable deliverable) {
        recordDeliverableChange(actorId, deliverable, ChangeType.UPDATED, deliverable.getUpdatedAt());
    }

    private void recordDeliverableChange(UUID actorId, Deliverable deliverable, ChangeType changeType,
                                         LocalDateTime occurredAt) {
        repository.insertTeamChange(new TeamChange(actorId, deliverable.getTeamId(), TargetType.DELIVERABLE,
                deliverable.getId(), deliverable.getTitle(), changeType, occurredAt, null, null, null));
    }

    public void recordAnnouncementCreated(UUID actorId, Announcement announcement, LocalDateTime occurredAt) {
        repository.insertAnnouncement(actorId, announcement, ChangeType.CREATED, occurredAt);
    }

    public void recordAnnouncementUpdated(UUID actorId, Announcement announcement, LocalDateTime occurredAt) {
        repository.insertAnnouncement(actorId, announcement, ChangeType.UPDATED, occurredAt);
    }
}
