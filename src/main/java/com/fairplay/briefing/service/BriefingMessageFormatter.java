package com.fairplay.briefing.service;

import com.fairplay.briefing.dto.BriefingEventType;
import com.fairplay.briefing.dto.TeamBriefingResponse.Item;
import com.fairplay.briefing.service.BriefingPriorityService.RankedChange;
import com.fairplay.task.entity.TaskStatus;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import org.springframework.stereotype.Component;

@Component
public class BriefingMessageFormatter {
    public Item format(RankedChange ranked, LocalDateTime asOf) {
        var change = ranked.change();
        String changeDescription = switch (ranked.type()) {
            case "TASK_REVISING", "TASK_REVISING_DUE_SOON" -> "작업이 수정 중으로 변경됐어요.";
            case "TASK_BECAME_OVERDUE" -> "작업의 마감일이 지났어요.";
            case "TASK_COMPLETED" -> "작업이 완료됐어요.";
            case "TASK_DUE_CHANGED" -> "작업의 마감일이 변경됐어요.";
            case "TASK_ASSIGNEES_CHANGED" -> "작업의 담당 정보가 변경됐어요.";
            case "TASK_COMMENT_CREATED" -> "작업에 댓글 " + change.newCommentCount() + "건이 추가됐어요.";
            case "TASK_CREATED" -> "작업이 새로 추가됐어요.";
            case "DELIVERABLE_CREATED" -> "자료가 등록됐어요.";
            case "DELIVERABLE_UPDATED" -> "자료가 수정됐어요.";
            default -> "작업이 " + statusLabel(change.status()) + " 상태로 변경됐어요.";
        };
        return new Item(change.id(), ranked.type(), ranked.priority(), change.title(), changeDescription,
                description(ranked, asOf), change.targetType(), change.targetId(), change.status(),
                change.dueAt(), change.occurredAt());
    }

    private String description(RankedChange ranked, LocalDateTime asOf) {
        var change = ranked.change();
        var facts = new ArrayList<String>();
        var firstDeadlineChange = change.events().stream()
                .filter(event -> event.type() == BriefingEventType.TASK_DUE_CHANGED).findFirst();
        if (firstDeadlineChange.isPresent()) {
            String previousValue = firstDeadlineChange.get().data().path("previousDueAt").asString();
            LocalDateTime previousDueAt = LocalDateTime.parse(previousValue);
            if (!previousDueAt.equals(change.dueAt())) {
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern(
                        previousDueAt.getYear() == change.dueAt().getYear() ? "M/d HH:mm" : "yyyy/M/d HH:mm");
                facts.add("마감 " + previousDueAt.format(formatter) + " → " + change.dueAt().format(formatter));
            }
        }
        if (change.dueAt() != null && change.status() != TaskStatus.DONE) {
            Duration remaining = Duration.between(asOf, change.dueAt());
            if (remaining.isNegative()) facts.add("마감 " + formatDuration(remaining.negated()) + " 지남");
            else if (remaining.compareTo(Duration.ofHours(24)) <= 0)
                facts.add("마감까지 " + formatDuration(remaining));
        }
        if (!ranked.type().equals("TASK_COMMENT_CREATED") && change.newCommentCount() > 0)
            facts.add("새 댓글 " + change.newCommentCount() + "건");
        return facts.isEmpty() ? null : String.join(" · ", facts);
    }

    private String statusLabel(TaskStatus status) {
        return switch (status) {
            case TODO -> "할 일";
            case IN_PROGRESS -> "진행 중";
            case REVISING -> "수정 중";
            case DONE -> "완료";
        };
    }

    private String formatDuration(Duration duration) {
        long seconds = Math.max(0, duration.getSeconds());
        if (seconds < 60) return "1분 미만";
        long minutes = (seconds + 59) / 60;
        long hours = minutes / 60;
        if (hours == 0) return minutes + "분";
        return hours + "시간" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + "분");
    }
}
