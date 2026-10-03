package com.fairplay.task.dto.request;

import com.fairplay.task.entity.TaskStatus;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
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
    private Integer weight;

    @JsonSetter(nulls = Nulls.FAIL)
    private OffsetDateTime dueAt;

    @JsonSetter(nulls = Nulls.FAIL)
    private TaskStatus status;

    @JsonSetter(nulls = Nulls.FAIL)
    @Size(min = 1)
    private List<@NotNull @Valid TaskAssigneeRequest> assignees;

    @JsonSetter(nulls = Nulls.FAIL)
    private UUID completionReviewerId;

    public boolean hasNoChanges() {
        return title == null && description == null && weight == null && dueAt == null
                && status == null && assignees == null && completionReviewerId == null;
    }

    public boolean changesDetails() {
        return title != null || description != null || weight != null || dueAt != null || assignees != null
                || completionReviewerId != null;
    }
}
