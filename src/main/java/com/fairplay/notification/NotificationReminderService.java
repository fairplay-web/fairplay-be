package com.fairplay.notification;

import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NotificationReminderService {
    private final NotificationReminderRepository notificationReminderRepository;
    private final NotificationEvents notificationEvents;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<Long> candidates() {
        return notificationReminderRepository.findCandidates(LocalDateTime.now(clock));
    }

    @Transactional
    public void enqueue(long roundId) {
        var round = notificationReminderRepository.findRoundForUpdate(roundId).orElse(null);
        if (round == null) return;
        LocalDateTime now = LocalDateTime.now(clock);
        if (round.status() != EvaluationRoundStatus.OPEN || !round.closesAt().isAfter(now)
                || round.closesAt().isAfter(now.plusHours(24))) return;
        for (var recipient : notificationReminderRepository.findUnsubmittedRecipients(round.spaceId(), roundId)) {
            notificationEvents.reminder(recipient.userId(), roundId, round.spaceId(), recipient.teamId(), round.scheduleId());
        }
    }
}
