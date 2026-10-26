package com.fairplay.meeting.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.Getter;

@Getter
@JsonIgnoreProperties(ignoreUnknown = true)
public class CreateMeetingMinuteRequest {
    @NotBlank @Size(max = 100)
    private String title;
    @NotNull
    private LocalDateTime meetingAt;
    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 100)
    private List<@NotNull UUID> attendeeIds = List.of();
    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 5000)
    private String agenda = "";
    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 20000)
    private String content = "";
    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 5000)
    private String decisions = "";

    @JsonSetter(nulls = Nulls.FAIL)
    public void setTitle(String title) {
        this.title = title.trim();
    }
}
