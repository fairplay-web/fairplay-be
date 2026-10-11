package com.fairplay.task.dto.request;

import com.fairplay.common.api.ApiException;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public class UpdateTaskContributionRequest {
    @NotNull @PositiveOrZero
    private Long expectedVersion;
    private String contributionDescription;
    @JsonIgnore
    private boolean contributionDescriptionPresent;

    public void setExpectedVersion(Long expectedVersion) {
        this.expectedVersion = expectedVersion;
    }

    @JsonSetter
    public void setContributionDescription(String contributionDescription) {
        this.contributionDescriptionPresent = true;
        this.contributionDescription = contributionDescription == null ? null : contributionDescription.strip();
    }

    @AssertTrue @JsonIgnore
    public boolean isValidDescription() {
        if (!contributionDescriptionPresent) return false;
        if (contributionDescription == null) return true;
        return contributionDescription.length() >= 10 && contributionDescription.length() <= 1000;
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw ApiException.invalidRequest();
    }
}
