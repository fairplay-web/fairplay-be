package com.fairplay.meeting.repository;

import com.fairplay.meeting.entity.MeetingMinute;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MeetingMinuteRepository extends JpaRepository<MeetingMinute, Long> {
    interface Summary {
        Long getId();
        Long getTeamId();
        UUID getAuthorId();
        String getAuthorName();
        String getTitle();
        LocalDateTime getMeetingAt();
        Integer getAttendeeCount();
        Long getVersion();
        LocalDateTime getCreatedAt();
        LocalDateTime getUpdatedAt();
    }

    @Query(value = """
            SELECT minute.id, minute.team_id AS "teamId", minute.author_id AS "authorId",
                author.name AS "authorName", minute.title, minute.meeting_at AS "meetingAt",
                (SELECT count(*) FROM meeting_minute_attendees attendee
                    WHERE attendee.meeting_minute_id = minute.id) AS "attendeeCount",
                minute.version, minute.created_at AS "createdAt", minute.updated_at AS "updatedAt"
            FROM meeting_minutes minute JOIN users author ON author.id = minute.author_id
            WHERE minute.team_id = :teamId
            ORDER BY minute.meeting_at DESC, minute.id DESC
            LIMIT :size OFFSET :offset
            """, nativeQuery = true)
    List<Summary> findSummaries(@Param("teamId") Long teamId, @Param("size") int size, @Param("offset") long offset);

    @Query("select minute.teamId from MeetingMinute minute where minute.id = :id")
    Optional<Long> findTeamIdById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select minute from MeetingMinute minute where minute.id = :id")
    Optional<MeetingMinute> findByIdForUpdate(@Param("id") Long id);
}
