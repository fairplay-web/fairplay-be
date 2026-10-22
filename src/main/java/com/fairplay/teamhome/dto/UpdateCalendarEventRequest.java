package com.fairplay.teamhome.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor(onConstructor_ = @JsonCreator)
@AllArgsConstructor
public class UpdateCalendarEventRequest {
    @NotNull @PositiveOrZero
    private Long expectedVersion;

    @NotBlank @Size(max = 80)
    private String title;

    @NotNull @Pattern(regexp = "meeting|milestone|work|review|other")
    private String kind;

    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 1000)
    private String notes;

    @NotNull
    private Boolean allDay;

    @NotNull
    private LocalDateTime startAt;

    @NotNull
    private LocalDateTime endAt;

    @NotNull
    private CalendarSchedule schedule;

    public CalendarEventRequest toEventRequest() {
        return new CalendarEventRequest(title, kind, notes, allDay, startAt, endAt, schedule);
    }
}
