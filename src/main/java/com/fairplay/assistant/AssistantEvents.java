package com.fairplay.assistant;

import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class AssistantEvents {
    private final AssistantEventRepository repository;

    public void teamChange(UUID actor, long teamId, String targetType, long targetId, String title,
                           String changeType, String fromStatus, String toStatus, Long commentId, LocalDateTime occurredAt) {
        repository.insertTeamChange(actor, teamId, targetType, targetId, title, changeType, fromStatus, toStatus, commentId, occurredAt);
    }

    public void announcement(UUID actor, long spaceId, long id, String title, String changeType, LocalDateTime occurredAt) {
        repository.insertAnnouncement(actor, spaceId, id, title, changeType, occurredAt);
    }
}
