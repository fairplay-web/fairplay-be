package com.fairplay.teamhome.repository;

import com.fairplay.teamhome.entity.CalendarEvent;
import jakarta.persistence.LockModeType;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CalendarEventRepository extends JpaRepository<CalendarEvent, Long> {
    List<CalendarEvent> findByTeamIdAndStartAtBeforeOrderByStartAtAscIdAsc(Long teamId, OffsetDateTime before);

    @Query("select e.teamId from CalendarEvent e where e.id = :id")
    Optional<Long> findTeamIdById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from CalendarEvent e where e.id = :id")
    Optional<CalendarEvent> findByIdForUpdate(@Param("id") Long id);
}
