package com.fairplay.meeting.dto;

import com.fairplay.meeting.entity.MeetingMinute;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record MeetingMinuteResponse(Long id, Long teamId, UUID authorId, String authorName, String title,
        LocalDateTime meetingAt, String agenda, String content, String decisions,
        List<MeetingMinuteAttendeeResponse> attendees, long version, LocalDateTime createdAt, LocalDateTime updatedAt) {
    public static MeetingMinuteResponse from(MeetingMinute minute, String authorName,
            List<MeetingMinuteAttendeeResponse> attendees) {
        return new MeetingMinuteResponse(minute.getId(), minute.getTeamId(), minute.getAuthorId(), authorName,
                minute.getTitle(), minute.getMeetingAt(), minute.getAgenda(), minute.getContent(), minute.getDecisions(),
                attendees, minute.getVersion(), minute.getCreatedAt(), minute.getUpdatedAt());
    }
}
