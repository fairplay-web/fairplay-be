package com.fairplay.teamhome.entity;

import com.fairplay.common.api.ApiException;
import com.fairplay.teamhome.dto.CalendarEventRequest;
import com.fairplay.teamhome.dto.CalendarSchedule;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Getter
@Entity
@Table(name = "calendar_events")
public class CalendarEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "team_id", nullable = false)
    private Long teamId;
    @Column(name = "author_id", nullable = false)
    private UUID authorId;
    @Column(nullable = false, length = 80)
    private String title;
    @Column(nullable = false, length = 20)
    private String kind;
    @Column(nullable = false, length = 1000)
    private String notes;
    @Column(name = "all_day", nullable = false)
    private boolean allDay;
    @Column(name = "start_at", nullable = false)
    private OffsetDateTime startAt;
    @Column(name = "end_at", nullable = false)
    private OffsetDateTime endAt;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private CalendarSchedule schedule;
    @Column(nullable = false)
    private long version;
    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;
    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected CalendarEvent() { }

    public CalendarEvent(Long teamId, UUID authorId, CalendarEventRequest request, OffsetDateTime now) {
        this.teamId = teamId;
        this.authorId = authorId;
        this.createdAt = now;
        apply(request, now);
    }

    public void revise(CalendarEventRequest request, OffsetDateTime now) {
        apply(request, now);
        version++;
    }

    private void apply(CalendarEventRequest request, OffsetDateTime now) {
        OffsetDateTime proposedStart = request.getStartAt().withOffsetSameInstant(ZoneOffset.UTC);
        OffsetDateTime proposedEnd = request.getEndAt().withOffsetSameInstant(ZoneOffset.UTC);
        if (!CalendarSchedule.validDate(proposedStart.toLocalDate())
                || !CalendarSchedule.validDate(proposedEnd.toLocalDate()) || !proposedEnd.isAfter(proposedStart)) {
            throw ApiException.invalidRequest();
        }
        CalendarSchedule proposedSchedule = request.getSchedule().validateAndNormalize(proposedStart.toLocalDate());
        Duration duration = Duration.between(proposedStart, proposedEnd);
        boolean continuousRange = "range".equals(proposedSchedule.mode());
        if (!continuousRange && duration.compareTo(Duration.ofDays(1)) > 0) throw ApiException.invalidRequest();
        if (request.getAllDay() && (!proposedStart.toLocalTime().equals(LocalTime.MIDNIGHT)
                || !proposedEnd.toLocalTime().equals(LocalTime.MIDNIGHT))) throw ApiException.invalidRequest();
        title = request.getTitle().trim();
        kind = request.getKind();
        notes = request.getNotes() == null ? "" : request.getNotes();
        allDay = request.getAllDay();
        startAt = proposedStart;
        endAt = proposedEnd;
        schedule = proposedSchedule;
        updatedAt = now;
    }

    public boolean overlaps(LocalDate from, LocalDate to) {
        OffsetDateTime windowStart = from.atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime windowEnd = to.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        if ("single".equals(schedule.mode()) || "range".equals(schedule.mode())) {
            return startAt.isBefore(windowEnd) && endAt.isAfter(windowStart);
        }
        Duration duration = Duration.between(startAt, endAt);
        // A timed occurrence may cross midnight, so also inspect the preceding date.
        for (LocalDate date = from.minusDays(1); !date.isAfter(to); date = date.plusDays(1)) {
            if (!schedule.occursOn(date, startAt.toLocalDate())) continue;
            OffsetDateTime occurrenceStart = date.atTime(startAt.toLocalTime()).atOffset(ZoneOffset.UTC);
            if (occurrenceStart.isBefore(windowEnd) && occurrenceStart.plus(duration).isAfter(windowStart)) return true;
        }
        return false;
    }
}
