package com.fairplay.meeting.dto;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record MeetingMinuteResponse(Long id, Long teamId, UUID authorId, String authorName, String title,
        LocalDateTime meetingAt, String agenda, String content, String decisions,
        List<MeetingMinuteAttendeeResponse> attendees, long version, LocalDateTime createdAt, LocalDateTime updatedAt) { }
