package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.assistant.AssistantWorkResponse.Filter;
import com.fairplay.assistant.AssistantWorkResponse.Workloads;
import com.fairplay.auth.security.CurrentUser;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.security.Principal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/spaces/{spaceId}/assistant")
public class AssistantWorkController {
    private final AssistantWorkService service;

    @GetMapping("/tasks")
    public AssistantWorkResponse tasks(Principal principal, @Positive @PathVariable long spaceId,
            @RequestParam(required = false) View view, @RequestParam(required = false) Scope scope,
            @Positive @RequestParam(required = false) Long teamId, @RequestParam Filter filter,
            @RequestParam(required = false) UUID assigneeId,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Min(1) @Max(100) @RequestParam(defaultValue = "20") int size) {
        return service.tasks(CurrentUser.id(principal), spaceId, view, scope, teamId, filter, assigneeId, page, size);
    }

    @GetMapping("/workloads")
    public Workloads workloads(Principal principal, @Positive @PathVariable long spaceId,
            @RequestParam(required = false) View view, @Positive @RequestParam long teamId) {
        return service.workloads(CurrentUser.id(principal), spaceId, view, teamId);
    }
}
