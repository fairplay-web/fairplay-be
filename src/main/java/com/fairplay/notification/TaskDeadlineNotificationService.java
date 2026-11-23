package com.fairplay.notification;

import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TaskDeadlineNotificationService {
    private final TaskDeadlineNotificationRepository taskDeadlineNotificationRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<TaskDeadlineNotificationRepository.Candidate> candidates() {
        LocalDate notificationDate = LocalDate.now(clock);
        List<TaskDeadlineNotificationRepository.Candidate> candidates = new ArrayList<>();
        for (TaskDeadlineStage stage : TaskDeadlineStage.values()) {
            candidates.addAll(taskDeadlineNotificationRepository.findCandidates(stage, notificationDate));
        }
        return candidates;
    }

    @Transactional
    public void enqueue(TaskDeadlineNotificationRepository.Candidate candidate) {
        teamLifecycleGuard.acquireSharedTeamLock(candidate.teamId());
        // 작업 변경과 같은 팀 → 작업 잠금 순서로 현재 담당자와 일정을 확정한다.
        var dueAt = taskDeadlineNotificationRepository.lockDeadline(candidate, LocalDate.now(clock));
        if (dueAt.isEmpty()) return;
        LocalDateTime now = LocalDateTime.now(clock);
        if (!dueAt.get().toLocalDate().equals(candidate.stage().dueDateOn(now.toLocalDate()))) return;
        taskDeadlineNotificationRepository.enqueueRecipients(candidate, dueAt.get(), now);
    }
}
