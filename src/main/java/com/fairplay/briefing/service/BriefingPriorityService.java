package com.fairplay.briefing.service;

import com.fairplay.briefing.dto.BriefingEventType;
import com.fairplay.briefing.dto.TeamBriefingResponse.Priority;
import com.fairplay.briefing.service.BriefingEventCollector.Change;
import com.fairplay.task.entity.TaskStatus;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class BriefingPriorityService {
    public record RankedChange(Change change, String type, Priority priority, int rank) {}

    public List<RankedChange> rank(List<Change> changes, UUID userId, LocalDateTime asOf) {
        return changes.stream()
                .map(change -> classify(change, userId, asOf))
                .sorted(
                        Comparator.comparingInt(RankedChange::rank)
                                .thenComparing(
                                        Comparator.comparingLong(
                                                        (RankedChange item) ->
                                                                item.change().lastPosition())
                                                .reversed()))
                .toList();
    }

    private RankedChange classify(Change change, UUID userId, LocalDateTime asOf) {
        boolean dueSoon =
                change.status() != TaskStatus.DONE
                        && change.dueAt() != null
                        && !change.dueAt().isBefore(asOf)
                        && !change.dueAt().isAfter(asOf.plusHours(24));
        if (change.status() == TaskStatus.REVISING
                && change.has(BriefingEventType.TASK_REVISING)
                && dueSoon) {
            return new RankedChange(change, "TASK_REVISING_DUE_SOON", Priority.ATTENTION, 1);
        }
        if (change.status() != TaskStatus.DONE
                && change.has(BriefingEventType.TASK_BECAME_OVERDUE)
                && change.dueAt().isBefore(asOf)) {
            return new RankedChange(change, "TASK_BECAME_OVERDUE", Priority.ATTENTION, 2);
        }
        if (dueSoon
                && (change.has(BriefingEventType.TASK_DUE_CHANGED)
                        || change.has(BriefingEventType.TASK_ASSIGNEES_CHANGED))) {
            return new RankedChange(
                    change,
                    change.has(BriefingEventType.TASK_DUE_CHANGED)
                            ? "TASK_DUE_CHANGED"
                            : "TASK_ASSIGNEES_CHANGED",
                    Priority.ATTENTION,
                    3);
        }
        if (change.has(BriefingEventType.TASK_DUE_CHANGED)) {
            return new RankedChange(change, "TASK_DUE_CHANGED", Priority.NORMAL, 4);
        }
        if (change.status() != TaskStatus.DONE && change.newlyAssignedTo(userId)) {
            String type =
                    change.has(BriefingEventType.TASK_CREATED)
                            ? "TASK_CREATED"
                            : "TASK_ASSIGNEES_CHANGED";
            return new RankedChange(change, type, Priority.NORMAL, 4);
        }
        if (change.status() == TaskStatus.DONE && change.has(BriefingEventType.TASK_COMPLETED)) {
            return new RankedChange(change, "TASK_COMPLETED", Priority.NORMAL, 5);
        }
        String type = change.events().getLast().type().name();
        // 현재 상태가 바뀌었다면 과거 완료·수정 중 이벤트를 현재 결과로 설명하지 않는다.
        if (change.status() == TaskStatus.REVISING && change.has(BriefingEventType.TASK_REVISING)) {
            type = "TASK_REVISING";
        } else if (type.equals("TASK_COMPLETED") || type.equals("TASK_REVISING")) {
            type = "TASK_STATUS_CHANGED";
        }
        return new RankedChange(change, type, Priority.NORMAL, 6);
    }
}
