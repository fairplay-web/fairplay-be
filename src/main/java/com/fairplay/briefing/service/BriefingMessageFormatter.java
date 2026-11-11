package com.fairplay.briefing.service;

import com.fairplay.briefing.dto.BriefingEventType;
import com.fairplay.briefing.dto.TeamBriefingResponse.Item;
import com.fairplay.briefing.service.BriefingPriorityService.RankedChange;
import com.fairplay.task.entity.TaskStatus;
import java.time.Duration;
import java.time.LocalDateTime;
import org.springframework.stereotype.Component;

@Component
public class BriefingMessageFormatter {
    public Item format(RankedChange ranked, LocalDateTime asOf) {
        var change = ranked.change();
        String title =
                switch (ranked.type()) {
                    case "TASK_REVISING", "TASK_REVISING_DUE_SOON" ->
                            change.title() + " 작업이 수정 중으로 변경됐어요.";
                    case "TASK_BECAME_OVERDUE" -> change.title() + " 작업의 마감일이 지났어요.";
                    case "TASK_COMPLETED" -> change.title() + " 작업이 완료됐어요.";
                    case "TASK_DUE_CHANGED" -> change.title() + " 작업의 마감일이 변경됐어요.";
                    case "TASK_ASSIGNEES_CHANGED" -> change.title() + " 작업의 담당 정보가 변경됐어요.";
                    case "TASK_COMMENT_CREATED" ->
                            change.title() + " 작업에 댓글 " + change.newCommentCount() + "건이 추가됐어요.";
                    case "TASK_CREATED" -> change.title() + " 작업이 새로 추가됐어요.";
                    case "DELIVERABLE_CREATED" -> change.title() + " 자료가 등록됐어요.";
                    case "DELIVERABLE_UPDATED" -> change.title() + " 자료가 수정됐어요.";
                    default -> change.title() + " 작업의 진행 상태가 변경됐어요.";
                };
        String description = description(ranked, asOf);
        return new Item(
                change.id(),
                ranked.type(),
                ranked.priority(),
                title,
                description,
                change.targetType(),
                change.targetId(),
                change.status(),
                change.dueAt(),
                change.occurredAt());
    }

    private String description(RankedChange ranked, LocalDateTime asOf) {
        var change = ranked.change();
        if (ranked.type().equals("TASK_BECAME_OVERDUE")) {
            return "마감일을 " + formatDuration(Duration.between(change.dueAt(), asOf)) + " 초과했어요.";
        }
        if (ranked.type().equals("TASK_REVISING_DUE_SOON")) {
            return "마감까지 " + formatDuration(Duration.between(asOf, change.dueAt())) + " 남았습니다.";
        }
        if (change.has(BriefingEventType.TASK_DUE_CHANGED)
                && change.has(BriefingEventType.TASK_ASSIGNEES_CHANGED)) {
            return "마감일과 담당 정보가 함께 변경됐습니다.";
        }
        if (change.has(BriefingEventType.TASK_DUE_CHANGED)
                && (change.has(BriefingEventType.TASK_STATUS_CHANGED)
                        || change.has(BriefingEventType.TASK_REVISING)
                        || change.has(BriefingEventType.TASK_COMPLETED))) {
            return "마감일과 진행 상태가 함께 변경됐습니다.";
        }
        if (ranked.type().equals("TASK_COMPLETED")) return "마지막 확인 이후 완료 상태로 변경됐습니다.";
        if (change.status() == TaskStatus.REVISING) return "완료 후 보완 중인 작업의 변경 내용을 확인해주세요.";
        return "마지막 확인 이후의 변경 내용을 확인해주세요.";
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
