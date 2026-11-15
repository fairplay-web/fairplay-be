package com.fairplay.teamhome.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.teamhome.dto.CalendarEventRequest;
import com.fairplay.teamhome.dto.CalendarEventResponse;
import com.fairplay.teamhome.dto.HomePreferencesResponse;
import com.fairplay.teamhome.dto.UpdateCalendarEventRequest;
import com.fairplay.teamhome.dto.UpdateHomePreferencesRequest;
import com.fairplay.teamhome.service.CalendarEventService;
import com.fairplay.teamhome.service.HomePreferencesService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TeamHomeController {
    private final CalendarEventService calendarEventService;
    private final HomePreferencesService homePreferencesService;

    @GetMapping("/teams/{teamId}/calendar-events")
    public List<CalendarEventResponse> getEvents(Principal principal, @Positive @PathVariable Long teamId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return calendarEventService.getEvents(CurrentUser.id(principal), teamId, from, to);
    }

    @PostMapping("/teams/{teamId}/calendar-events")
    public ResponseEntity<CalendarEventResponse> createEvent(Principal principal, @Positive @PathVariable Long teamId,
            @Valid @RequestBody CalendarEventRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(calendarEventService.create(CurrentUser.id(principal), teamId, request));
    }

    @PatchMapping("/calendar-events/{eventId}")
    public CalendarEventResponse updateEvent(Principal principal, @Positive @PathVariable Long eventId,
            @Valid @RequestBody UpdateCalendarEventRequest request) {
        return calendarEventService.update(CurrentUser.id(principal), eventId, request);
    }

    @DeleteMapping("/calendar-events/{eventId}")
    public ResponseEntity<Void> deleteEvent(Principal principal, @Positive @PathVariable Long eventId,
            @PositiveOrZero @RequestParam long expectedVersion) {
        calendarEventService.delete(CurrentUser.id(principal), eventId, expectedVersion);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/teams/{teamId}/home-preferences/me")
    public HomePreferencesResponse getPreferences(Principal principal, @Positive @PathVariable Long teamId) {
        return homePreferencesService.get(CurrentUser.id(principal), teamId);
    }

    @PatchMapping("/teams/{teamId}/home-preferences/me")
    public HomePreferencesResponse updatePreferences(Principal principal, @Positive @PathVariable Long teamId,
            @Valid @RequestBody UpdateHomePreferencesRequest request) {
        return homePreferencesService.update(CurrentUser.id(principal), teamId, request);
    }
}
