package com.fairplay.briefing.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.briefing.dto.TeamBriefingResponse;
import com.fairplay.briefing.exception.TeamBriefingException;
import com.fairplay.briefing.repository.BriefingRepository.Window;
import com.fairplay.briefing.repository.BriefingRepository;
import com.fairplay.common.api.ApiException;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TeamBriefingService {
    private static final int FIRST_VISIT_DAYS = 7;
    private static final int TOKEN_VALIDITY_MINUTES = 15;
    private static final int HIGHLIGHT_LIMIT = 2;
    private final MembershipAccess membershipAccess;
    private final TeamRepository teamRepository;
    private final BriefingRepository briefingRepository;
    private final BriefingEventCollector eventCollector;
    private final BriefingPriorityService priorityService;
    private final BriefingMessageFormatter messageFormatter;
    private final Clock clock;

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public TeamBriefingResponse getBriefing(UUID userId, long teamId) {
        requireTeamMember(userId, teamId);
        LocalDateTime asOf = LocalDateTime.now(clock);
        var checkpoint = briefingRepository.findCheckpoint(userId, teamId);
        long afterPosition = checkpoint == null ? 0 : checkpoint.position();
        long throughPosition = briefingRepository.latestPublishedPosition();
        LocalDateTime firstVisitSince = checkpoint == null ? asOf.minusDays(FIRST_VISIT_DAYS) : null;
        var events = briefingRepository.findVisibleEvents(teamId, afterPosition, throughPosition, firstVisitSince);
        var items =
                priorityService.rank(eventCollector.collect(events), userId, asOf).stream()
                        .map(change -> messageFormatter.format(change, asOf))
                        .toList();
        var highlights = items.stream().limit(HIGHLIGHT_LIMIT).toList();
        UUID token = null;
        if (!items.isEmpty()) {
            token = UUID.randomUUID();
            briefingRepository.saveWindow(
                    new Window(
                            token,
                            userId,
                            teamId,
                            afterPosition,
                            throughPosition,
                            asOf,
                            asOf.plusMinutes(TOKEN_VALIDITY_MINUTES)));
        }
        String headline =
                items.isEmpty() ? "새로운 변경 사항이 없어요." : "팀에 중요한 변화가 " + highlights.size() + "가지 있어요.";
        return new TeamBriefingResponse(
                teamId,
                asOf,
                !items.isEmpty(),
                checkpoint == null ? null : checkpoint.lastReadAt(),
                headline,
                items.size(),
                highlights,
                items,
                items.size() - highlights.size(),
                token);
    }

    @Transactional
    public void acknowledge(UUID userId, long teamId, UUID token) {
        requireTeamMember(userId, teamId);
        Window window = briefingRepository.findWindow(token);
        if (!window.userId().equals(userId)) throw ApiException.forbidden();
        if (window.teamId() != teamId) throw TeamBriefingException.scopeMismatch();
        if (!LocalDateTime.now(clock).isBefore(window.expiresAt()))
            throw TeamBriefingException.expired();
        briefingRepository.acknowledge(window);
    }

    private void requireTeamMember(UUID userId, long teamId) {
        if (!teamRepository.existsById(teamId)) throw TeamException.teamNotFound();
        membershipAccess.requireApprovedTeamMember(teamId, userId);
    }
}
