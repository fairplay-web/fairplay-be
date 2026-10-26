package com.fairplay.announcement.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor(onConstructor_ = @JsonCreator)
public class CreateAnnouncementRequest {
    @NotBlank @Size(max = 100)
    private String title;

    @NotBlank @Size(max = 5000)
    private String content;

    @JsonSetter(nulls = Nulls.FAIL)
    private Boolean pinned = false;

    public boolean pinnedOrFalse() {
        return Boolean.TRUE.equals(pinned);
    }
}
