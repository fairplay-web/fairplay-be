package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.assistant.AssistantBriefingResponse.Acknowledged;
import com.fairplay.assistant.AssistantBriefingResponse.Changes;
import com.fairplay.auth.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/spaces/{spaceId}/assistant")
public class AssistantBriefingController {
    private final AssistantBriefingService service;
    public record AcknowledgeRequest(@NotNull UUID briefingToken) {}

    @GetMapping("/briefing")
    public AssistantBriefingResponse briefing(Principal principal, @Positive @PathVariable long spaceId,
            @RequestParam(required = false) View view, @RequestParam(required = false) Scope scope,
            @Positive @RequestParam(required = false) Long teamId) {
        return service.briefing(CurrentUser.id(principal), spaceId, view, scope, teamId);
    }

    @GetMapping("/changes")
    public Changes changes(Principal principal, @Positive @PathVariable long spaceId, @RequestParam UUID briefingToken,
            @RequestParam(required = false) String cursor, @Min(1) @Max(100) @RequestParam(defaultValue = "20") int size) {
        return service.changes(CurrentUser.id(principal), spaceId, briefingToken, cursor, size);
    }

    @PostMapping("/acknowledgements")
    public Acknowledged acknowledge(Principal principal, @Positive @PathVariable long spaceId,
            @Valid @RequestBody AcknowledgeRequest request) {
        return service.acknowledge(CurrentUser.id(principal), spaceId, request.briefingToken());
    }
}
