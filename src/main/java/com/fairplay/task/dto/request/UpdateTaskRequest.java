package com.fairplay.task.dto.request;

import com.fairplay.task.entity.TaskStatus;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import tools.jackson.databind.annotation.JsonDeserialize;

@Getter
@NoArgsConstructor(onConstructor_ = @JsonCreator)
@AllArgsConstructor
public class UpdateTaskRequest {
    @NotNull @PositiveOrZero
    private Long expectedVersion;

    @JsonSetter(nulls = Nulls.FAIL)
    @Pattern(regexp = "(?s).*\\S.*") @Size(max = 100)
    private String title;

    @JsonSetter(nulls = Nulls.FAIL)
    @Pattern(regexp = "(?s).*\\S.*") @Size(max = 1000)
    private String description;

    @JsonSetter(nulls = Nulls.FAIL)
    @JsonDeserialize(using = EstimatedMinutesDeserializer.class)
    private Integer estimatedMinutes;

    @JsonSetter(nulls = Nulls.FAIL)
    private LocalDateTime startAt;

    @JsonSetter(nulls = Nulls.FAIL)
    private LocalDateTime dueAt;

    @JsonSetter(nulls = Nulls.FAIL)
    private TaskStatus status;

    @JsonSetter(nulls = Nulls.FAIL)
    @Size(min = 1)
    private List<@NotNull @Valid TaskAssigneeRequest> assignees;

    @Pattern(regexp = "(?s).*\\S.*") @Size(max = 500)
    private String delayReason;

    @JsonSetter(nulls = Nulls.FAIL)
    public void setDelayReason(String delayReason) {
        this.delayReason = delayReason.strip();
    }

    public boolean hasNoChanges() {
        return !changesDetails() && status == null && delayReason == null;
    }

    public boolean changesDetails() {
        return changesContent() || assignees != null;
    }

    public boolean changesContent() {
        return title != null || description != null || estimatedMinutes != null || startAt != null || dueAt != null;
    }
}
