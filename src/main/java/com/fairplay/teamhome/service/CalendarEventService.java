package com.fairplay.teamhome.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import com.fairplay.teamhome.dto.CalendarEventRequest;
import com.fairplay.teamhome.dto.CalendarEventResponse;
import com.fairplay.teamhome.dto.CalendarSchedule;
import com.fairplay.teamhome.dto.UpdateCalendarEventRequest;
import com.fairplay.teamhome.entity.CalendarEvent;
import com.fairplay.teamhome.exception.CalendarEventException;
import com.fairplay.teamhome.repository.CalendarEventRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class CalendarEventService {
    private final CalendarEventRepository calendarEventRepository;
    private final TeamRepository teamRepository;
    private final MembershipAccess membershipAccess;
    private final TeamLifecycleGuard lifecycleGuard;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<CalendarEventResponse> getEvents(UUID userId, Long teamId, LocalDate from, LocalDate to) {
        if (!CalendarSchedule.validDate(from) || !CalendarSchedule.validDate(to)
                || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= 62) throw ApiException.invalidRequest();
        requireMember(teamId, userId);
        return calendarEventRepository.findByTeamIdAndStartAtBeforeOrderByStartAtAscIdAsc(teamId,
                        to.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC)).stream()
                .filter(event -> event.overlaps(from, to)).map(CalendarEventResponse::from).toList();
    }

    public CalendarEventResponse create(UUID userId, Long teamId, CalendarEventRequest request) {
        lifecycleGuard.work(teamId);
        requireMember(teamId, userId);
        lifecycleGuard.requireWorkUnlocked(teamId);
        return CalendarEventResponse.from(calendarEventRepository.save(new CalendarEvent(teamId, userId, request, OffsetDateTime.now(clock))));
    }

    public CalendarEventResponse update(UUID userId, Long eventId, UpdateCalendarEventRequest request) {
        CalendarEvent event = lockEvent(userId, eventId, request.getExpectedVersion());
        event.revise(request.toEventRequest(), OffsetDateTime.now(clock));
        return CalendarEventResponse.from(event);
    }

    public void delete(UUID userId, Long eventId, long expectedVersion) {
        calendarEventRepository.delete(lockEvent(userId, eventId, expectedVersion));
    }

    private CalendarEvent lockEvent(UUID userId, Long eventId, long expectedVersion) {
        Long teamId = calendarEventRepository.findTeamIdById(eventId).orElseThrow(CalendarEventException::notFound);
        lifecycleGuard.work(teamId);
        requireMember(teamId, userId);
        CalendarEvent event = calendarEventRepository.findByIdForUpdate(eventId).orElseThrow(CalendarEventException::notFound);
        lifecycleGuard.requireWorkUnlocked(teamId);
        if (event.getVersion() != expectedVersion) throw CalendarEventException.versionConflict();
        return event;
    }

    private void requireMember(Long teamId, UUID userId) {
        if (!teamRepository.existsById(teamId)) throw TeamException.teamNotFound();
        membershipAccess.requireApprovedTeamMember(teamId, userId);
    }
}
