package com.fairplay.teamhome.repository;

import com.fairplay.teamhome.entity.CalendarEvent;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CalendarEventRepository extends JpaRepository<CalendarEvent, Long> {
    // until and dates identify occurrence starts; include the duration to retain overnight events.
    @Query(value = """
            SELECT event.* FROM calendar_events event
            WHERE event.team_id = :teamId AND event.start_at < :windowEnd
              AND (
                (event.schedule ->> 'mode' IN ('single', 'range') AND event.end_at > :windowStart)
                OR (event.schedule ->> 'mode' = 'multiple'
                    AND CAST(event.schedule -> 'dates' ->> -1 AS date)
                        + CAST(event.start_at AS time) + (event.end_at - event.start_at) > :windowStart)
                OR (event.schedule ->> 'mode' = 'repeat'
                    AND (event.schedule ->> 'until' IS NULL
                        OR CAST(event.schedule ->> 'until' AS date)
                            + CAST(event.start_at AS time) + (event.end_at - event.start_at) > :windowStart))
              )
            ORDER BY event.start_at, event.id
            """, nativeQuery = true)
    List<CalendarEvent> findOverlappingCandidates(@Param("teamId") Long teamId,
            @Param("windowStart") LocalDateTime windowStart, @Param("windowEnd") LocalDateTime windowEnd);

    @Query("select e.teamId from CalendarEvent e where e.id = :id")
    Optional<Long> findTeamIdById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from CalendarEvent e where e.id = :id")
    Optional<CalendarEvent> findByIdForUpdate(@Param("id") Long id);
}
