package com.fairplay.deliverable.dto;

import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Getter;

@Getter
public class UpdateDeliverableRequest {
    @NotNull @PositiveOrZero private Long expectedVersion;
    @JsonSetter(nulls = Nulls.FAIL) @Pattern(regexp = "(?s).*\\S.*") @Size(max = 100)
    private String title;
    @Size(max = 2000) private String description;
    @JsonSetter(nulls = Nulls.FAIL) private DeliverableCategory category;
    @JsonSetter(nulls = Nulls.FAIL) @Pattern(regexp = "(?s).*\\S.*")
    private String textOrUrl;
    @JsonIgnore private boolean descriptionPresent;

    @JsonSetter("description")
    public void setDescription(String value) { description = value; descriptionPresent = true; }
    @JsonSetter("type")
    public void rejectType(Object value) { throw DeliverableException.invalidRequest(); }
    @JsonSetter("taskId")
    public void rejectTaskId(Object value) { throw DeliverableException.invalidRequest(); }
    @JsonAnySetter
    public void rejectUnknown(String name, Object value) { throw DeliverableException.invalidRequest(); }
    public boolean hasChanges() { return title != null || descriptionPresent || category != null || textOrUrl != null; }
}
