package com.fairplay.meeting.entity;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(name = "meeting_minutes")
public class MeetingMinute {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false, updatable = false)
    private Long teamId;
    @Column(nullable = false, updatable = false)
    private UUID authorId;
    @Column(nullable = false, length = 100)
    private String title;
    @Column(nullable = false)
    private LocalDateTime meetingAt;
    @Column(nullable = false, length = 5000)
    private String agenda;
    @Column(nullable = false, length = 20000)
    private String content;
    @Column(nullable = false, length = 5000)
    private String decisions;
    @ElementCollection
    @CollectionTable(name = "meeting_minute_attendees", joinColumns = @JoinColumn(name = "meeting_minute_id"))
    @Column(name = "user_id", nullable = false)
    private Set<UUID> attendeeIds = new LinkedHashSet<>();
    @Column(nullable = false)
    private long version;
    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;
    @Column(nullable = false)
    private LocalDateTime updatedAt;

    protected MeetingMinute() { }

    public MeetingMinute(Long teamId, UUID authorId, String title, LocalDateTime meetingAt,
                         String agenda, String content, String decisions, Set<UUID> attendeeIds, LocalDateTime now) {
        this.teamId = teamId;
        this.authorId = authorId;
        this.createdAt = now;
        apply(title, meetingAt, agenda, content, decisions, attendeeIds, now);
    }

    public void revise(String title, LocalDateTime meetingAt, String agenda, String content, String decisions,
                       Set<UUID> attendeeIds, LocalDateTime now) {
        apply(title, meetingAt, agenda, content, decisions, attendeeIds, now);
        version++;
    }

    private void apply(String title, LocalDateTime meetingAt, String agenda, String content, String decisions,
                       Set<UUID> attendeeIds, LocalDateTime now) {
        this.title = title;
        this.meetingAt = meetingAt;
        this.agenda = agenda;
        this.content = content;
        this.decisions = decisions;
        Set<UUID> proposedAttendees = Set.copyOf(attendeeIds);
        this.attendeeIds.clear();
        this.attendeeIds.addAll(proposedAttendees);
        this.updatedAt = now;
    }
}
