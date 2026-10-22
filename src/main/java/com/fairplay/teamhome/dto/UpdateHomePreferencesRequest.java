package com.fairplay.teamhome.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor(onConstructor_ = @JsonCreator)
@AllArgsConstructor
public class UpdateHomePreferencesRequest {
    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 11)
    private List<@NotNull String> widgets;

    @JsonSetter(nulls = Nulls.FAIL) @Size(max = 3000)
    private String memo;
}
