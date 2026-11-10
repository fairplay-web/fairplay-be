package com.fairplay.assistant;

import lombok.RequiredArgsConstructor;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class AssistantEventPublisher {
    private final AssistantEventRepository repository;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${app.assistant.publication-delay:1000}")
    @Transactional
    public void publishCommittedEvents() {
        repository.publishCommittedEvents(LocalDateTime.now(clock));
    }
}
