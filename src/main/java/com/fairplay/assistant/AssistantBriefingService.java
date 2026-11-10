package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.assistant.AssistantBriefingRepository.BriefingWindow;
import com.fairplay.assistant.AssistantBriefingResponse.Acknowledged;
import com.fairplay.assistant.AssistantBriefingResponse.Attention;
import com.fairplay.assistant.AssistantBriefingResponse.Changes;
import com.fairplay.common.api.ApiException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AssistantBriefingService {
    private static final int FIRST_VISIT_DAYS = 7;
    private static final int TOKEN_VALIDITY_MINUTES = 15;
    private static final int PREVIEW_SIZE = 5;

    private final AssistantAccess access;
    private final AssistantBriefingRepository briefingRepository;
    private final AssistantWorkRepository workRepository;
    private final AssistantChangeRepository changeRepository;
    private final AssistantBriefingCursor briefingCursor;
    private final Clock clock;

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public AssistantBriefingResponse briefing(UUID userId, long spaceId, View view, Scope scope, Long teamId) {
        var context = access.resolveAuthorizedContext(userId, spaceId, view, scope, teamId);
        LocalDateTime asOf = LocalDateTime.now(clock);
        var checkpoint = briefingRepository.findAcknowledgementCheckpoint(context);
        boolean isFirstVisit = checkpoint == null;
        var window = new BriefingWindow(UUID.randomUUID(), context, isFirstVisit ? 0 : checkpoint.position(),
                briefingRepository.latestPublishedPosition(), isFirstVisit ? asOf.minusDays(FIRST_VISIT_DAYS) : null,
                asOf, asOf.plusMinutes(TOKEN_VALIDITY_MINUTES));
        briefingRepository.save(window);

        Attention attention = findAttention(context, asOf);
        long badgeCount = badgeCount(context, asOf, attention);
        return new AssistantBriefingResponse(spaceId, context.view(), context.scope(), context.teamId(), asOf,
                badgeCount, attention, readChanges(window, null, PREVIEW_SIZE), window.token(),
                isFirstVisit ? null : checkpoint.acknowledgedAt(), isFirstVisit);
    }

    private Attention findAttention(AssistantContext context, LocalDateTime asOf) {
        if (context.view() == View.MEMBER && context.teamId() == null) {
            return new Attention(0, 0, List.of(), 0);
        }
        var counts = workRepository.countDeadlines(context, asOf);
        if (context.view() == View.MANAGER) {
            return new Attention(counts.overdueTasks(), counts.dueSoonTasks(), List.of(), counts.overdueTeams());
        }
        return new Attention(counts.overdueTasks(), counts.dueSoonTasks(),
                briefingRepository.pendingEvaluations(context, asOf), 0);
    }

    private long badgeCount(AssistantContext context, LocalDateTime asOf, Attention attention) {
        if (context.view() == View.MANAGER) return attention.overdueTeamCount();
        if (context.teamId() == null) return 0;
        long pendingEvaluations = attention.pendingEvaluations().size();
        if (context.scope() == Scope.MY) {
            return attention.overdueTaskCount() + attention.dueSoonTaskCount() + pendingEvaluations;
        }
        var myContext = new AssistantContext(context.userId(), context.spaceId(), View.MEMBER, Scope.MY, context.teamId());
        var myCounts = workRepository.countDeadlines(myContext, asOf);
        return myCounts.overdueTasks() + myCounts.dueSoonTasks() + pendingEvaluations;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Changes changes(UUID userId, long spaceId, UUID token, String cursor, int size) {
        if (size < 1 || size > 100) throw ApiException.invalidRequest();
        return readChanges(requireValidBriefingWindow(userId, spaceId, token), cursor, size);
    }

    @Transactional
    public Acknowledged acknowledge(UUID userId, long spaceId, UUID token) {
        var window = requireValidBriefingWindow(userId, spaceId, token);
        var saved = briefingRepository.acknowledge(window);
        var context = window.context();
        return new Acknowledged(saved.acknowledgedAt(), context.view(), context.changeScope(), context.teamId());
    }

    private Changes readChanges(BriefingWindow window, String cursor, int size) {
        Long beforePosition = briefingCursor.decode(window.token(), cursor);
        if (beforePosition != null && (beforePosition <= window.afterPosition() || beforePosition > window.throughPosition())) {
            throw ApiException.invalidRequest();
        }
        var page = changeRepository.findPage(window, beforePosition, size);
        return new Changes(page.items(), page.totalCount(), page.nextPosition() == null ? null
                : briefingCursor.encode(window.token(), page.nextPosition()));
    }

    private BriefingWindow requireValidBriefingWindow(UUID userId, long spaceId, UUID token) {
        var window = briefingRepository.findBriefingWindow(token);
        var expected = window.context();
        if (!expected.userId().equals(userId)) throw ApiException.forbidden();
        if (expected.spaceId() != spaceId) throw AssistantException.scopeMismatch();
        if (!LocalDateTime.now(clock).isBefore(window.expiresAt())) throw AssistantException.expired();
        AssistantContext current;
        try {
            current = access.resolveAuthorizedContext(userId, spaceId, expected.view(), expected.scope(), expected.teamId());
        } catch (ApiException failure) {
            if (failure.getStatus() == HttpStatus.BAD_REQUEST) throw AssistantException.scopeMismatch();
            throw failure;
        }
        if (!current.equals(expected)) throw AssistantException.scopeMismatch();
        return window;
    }
}
