package com.fairplay.meeting.dto;

import com.fairplay.meeting.repository.MeetingMinuteRepository.Summary;
import java.time.LocalDateTime;
import java.util.UUID;

public record MeetingMinuteSummaryResponse(Long id, Long teamId, UUID authorId, String authorName, String title,
        LocalDateTime meetingAt, int attendeeCount, long version, LocalDateTime createdAt, LocalDateTime updatedAt) {
    public static MeetingMinuteSummaryResponse from(Summary summary) {
        return new MeetingMinuteSummaryResponse(summary.getId(), summary.getTeamId(), summary.getAuthorId(),
                summary.getAuthorName(), summary.getTitle(), summary.getMeetingAt(), summary.getAttendeeCount(),
                summary.getVersion(), summary.getCreatedAt(), summary.getUpdatedAt());
    }
}
