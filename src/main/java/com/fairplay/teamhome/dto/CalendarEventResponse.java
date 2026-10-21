package com.fairplay.teamhome.dto;

import com.fairplay.teamhome.entity.CalendarEvent;
import java.time.LocalDateTime;
import java.util.UUID;

public record CalendarEventResponse(Long id, Long teamId, UUID authorId, String title, String kind, String notes,
                                    boolean allDay, LocalDateTime startAt, LocalDateTime endAt,
                                    CalendarSchedule schedule, long version,
                                    LocalDateTime createdAt, LocalDateTime updatedAt) {
    public static CalendarEventResponse from(CalendarEvent event) {
        return new CalendarEventResponse(event.getId(), event.getTeamId(), event.getAuthorId(), event.getTitle(),
                event.getKind(), event.getNotes(), event.isAllDay(), event.getStartAt(), event.getEndAt(),
                event.getSchedule(), event.getVersion(), event.getCreatedAt(), event.getUpdatedAt());
    }
}
