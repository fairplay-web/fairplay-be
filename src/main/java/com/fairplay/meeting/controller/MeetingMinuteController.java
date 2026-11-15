package com.fairplay.meeting.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.meeting.dto.CreateMeetingMinuteRequest;
import com.fairplay.meeting.dto.MeetingMinuteResponse;
import com.fairplay.meeting.dto.MeetingMinuteSummaryResponse;
import com.fairplay.meeting.dto.UpdateMeetingMinuteRequest;
import com.fairplay.meeting.service.MeetingMinuteService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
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
public class MeetingMinuteController {
    private final MeetingMinuteService meetingMinuteService;

    @GetMapping("/teams/{teamId}/meeting-minutes")
    public List<MeetingMinuteSummaryResponse> list(Principal principal, @Positive @PathVariable Long teamId,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Positive @Max(100) @RequestParam(defaultValue = "20") int size) {
        return meetingMinuteService.list(CurrentUser.id(principal), teamId, page, size);
    }

    @GetMapping("/meeting-minutes/{meetingMinuteId}")
    public MeetingMinuteResponse get(Principal principal, @Positive @PathVariable Long meetingMinuteId) {
        return meetingMinuteService.get(CurrentUser.id(principal), meetingMinuteId);
    }

    @PostMapping("/teams/{teamId}/meeting-minutes")
    public ResponseEntity<MeetingMinuteResponse> create(Principal principal, @Positive @PathVariable Long teamId,
            @Valid @RequestBody CreateMeetingMinuteRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(meetingMinuteService.create(CurrentUser.id(principal), teamId, request));
    }

    @PatchMapping("/meeting-minutes/{meetingMinuteId}")
    public MeetingMinuteResponse update(Principal principal, @Positive @PathVariable Long meetingMinuteId,
            @Valid @RequestBody UpdateMeetingMinuteRequest request) {
        return meetingMinuteService.update(CurrentUser.id(principal), meetingMinuteId, request);
    }

    @DeleteMapping("/meeting-minutes/{meetingMinuteId}")
    public ResponseEntity<Void> delete(Principal principal, @Positive @PathVariable Long meetingMinuteId,
            @PositiveOrZero @RequestParam long expectedVersion) {
        meetingMinuteService.delete(CurrentUser.id(principal), meetingMinuteId, expectedVersion);
        return ResponseEntity.noContent().build();
    }
}
