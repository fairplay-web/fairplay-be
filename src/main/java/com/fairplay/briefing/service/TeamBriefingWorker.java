package com.fairplay.briefing.service;

import com.fairplay.briefing.repository.BriefingEventRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class TeamBriefingWorker {
    private final BriefingEventRepository briefingEventRepository;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${app.team-briefing.publication-delay:1000}")
    @Transactional
    public void publishChanges() {
        briefingEventRepository.collectOverdueAndPublish(LocalDateTime.now(clock));
    }
}
