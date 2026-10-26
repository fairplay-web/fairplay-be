package com.fairplay.meeting.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.Getter;

@Getter
@JsonIgnoreProperties(ignoreUnknown = true)
public class UpdateMeetingMinuteRequest {
    @NotNull @PositiveOrZero
    private Long expectedVersion;
    private String title;
    @JsonSetter(nulls = Nulls.FAIL)
    private LocalDateTime meetingAt;
    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 100)
    private List<@NotNull UUID> attendeeIds;
    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 5000)
    private String agenda;
    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 20000)
    private String content;
    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 5000)
    private String decisions;

    @JsonSetter(nulls = Nulls.FAIL)
    public void setTitle(String title) {
        this.title = title.trim();
    }

    public boolean hasChanges() {
        return title != null || meetingAt != null || attendeeIds != null
                || agenda != null || content != null || decisions != null;
    }
}
