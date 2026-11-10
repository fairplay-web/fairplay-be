package com.fairplay.assistant;

import com.fairplay.assistant.AssistantContext.Scope;
import com.fairplay.assistant.AssistantContext.View;
import com.fairplay.assistant.AssistantBriefingRepository.Window;
import com.fairplay.assistant.AssistantBriefingResponse.*;
import com.fairplay.assistant.AssistantWorkResponse.Filter;
import com.fairplay.common.api.ApiException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AssistantBriefingService {
    private final AssistantAccess access;
    private final AssistantBriefingRepository repository;
    private final AssistantWorkRepository work;
    private final AssistantBriefingCursor cursors;
    private final Clock clock;

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public AssistantBriefingResponse briefing(UUID userId, long spaceId, View view, Scope scope, Long teamId) {
        var context = access.resolve(userId, spaceId, view, scope, teamId);
        LocalDateTime asOf = LocalDateTime.now(clock);
        var previous = repository.checkpoint(context);
        var window = new Window(UUID.randomUUID(), context, previous == null ? 0 : previous.position(),
                repository.upperPosition(), previous == null ? asOf.minusDays(7) : null, asOf, asOf.plusMinutes(15));
        repository.save(window);
        long overdue = work.count(context, Filter.OVERDUE, asOf);
        long dueSoon = work.count(context, Filter.DUE_SOON, asOf);
        var pending = repository.pendingEvaluations(context, asOf);
        long overdueTeams = context.view() == View.MANAGER ? work.overdueTeams(context, asOf) : 0;
        var own = new AssistantContext(userId, spaceId, View.MEMBER, Scope.MY, context.teamId());
        long badge = context.view() == View.MANAGER ? overdueTeams
                : work.count(own, Filter.OVERDUE, asOf) + work.count(own, Filter.DUE_SOON, asOf) + pending.size();
        return new AssistantBriefingResponse(spaceId, context.view(), context.scope(), context.teamId(), asOf, badge,
                new Attention(overdue, dueSoon, pending, overdueTeams), changes(window, null, 5), window.token(),
                previous == null ? null : previous.at(), previous == null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Changes changes(UUID userId, long spaceId, UUID token, String cursor, int size) {
        if (size < 1 || size > 100) throw ApiException.invalidRequest();
        return changes(requireWindow(userId, spaceId, token), cursor, size);
    }

    @Transactional
    public Acknowledged acknowledge(UUID userId, long spaceId, UUID token) {
        var window = requireWindow(userId, spaceId, token);
        var saved = repository.acknowledge(window);
        var context = window.context();
        return new Acknowledged(saved.at(), context.view(), context.changeScope(), context.teamId());
    }

    private Changes changes(Window window, String cursor, int size) {
        Long before = cursors.decode(window.token(), cursor);
        if (before != null && (before <= window.from() || before > window.through())) throw ApiException.invalidRequest();
        var page = repository.changes(window, before, size);
        return new Changes(page.items(), page.totalCount(), page.nextPosition() == null ? null
                : cursors.encode(window.token(), page.nextPosition()));
    }

    private Window requireWindow(UUID userId, long spaceId, UUID token) {
        var window = repository.window(token);
        var expected = window.context();
        if (!expected.userId().equals(userId)) throw ApiException.forbidden();
        if (expected.spaceId() != spaceId) throw AssistantException.scopeMismatch();
        if (!LocalDateTime.now(clock).isBefore(window.expiresAt())) throw AssistantException.expired();
        AssistantContext current;
        try {
            current = access.resolve(userId, spaceId, expected.view(), expected.scope(), expected.teamId());
        } catch (ApiException failure) {
            if (failure.getStatus() == HttpStatus.BAD_REQUEST) throw AssistantException.scopeMismatch();
            throw failure;
        }
        if (!current.equals(expected)) throw AssistantException.scopeMismatch();
        return window;
    }
}
