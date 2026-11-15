package com.fairplay.meeting.service;

import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.meeting.dto.CreateMeetingMinuteRequest;
import com.fairplay.meeting.dto.MeetingMinuteAttendeeResponse;
import com.fairplay.meeting.dto.MeetingMinuteResponse;
import com.fairplay.meeting.dto.MeetingMinuteSummaryResponse;
import com.fairplay.meeting.dto.UpdateMeetingMinuteRequest;
import com.fairplay.meeting.entity.MeetingMinute;
import com.fairplay.meeting.exception.MeetingMinuteException;
import com.fairplay.meeting.repository.MeetingMinuteRepository;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class MeetingMinuteService {
    private final MeetingMinuteRepository meetingMinuteRepository;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final UserRepository userRepository;
    private final MembershipAccess membershipAccess;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<MeetingMinuteSummaryResponse> list(UUID userId, Long teamId, int page, int size) {
        requireMember(teamId, userId);
        return meetingMinuteRepository.findSummaries(teamId, size, (long) page * size).stream()
                .map(MeetingMinuteSummaryResponse::from).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MeetingMinuteResponse get(UUID userId, Long id) {
        MeetingMinute minute = meetingMinuteRepository.findById(id).orElseThrow(MeetingMinuteException::notFound);
        membershipAccess.requireApprovedTeamMember(minute.getTeamId(), userId);
        return response(minute);
    }

    public MeetingMinuteResponse create(UUID userId, Long teamId, CreateMeetingMinuteRequest request) {
        teamLifecycleGuard.acquireSharedTeamLock(teamId);
        requireMember(teamId, userId);
        teamLifecycleGuard.requireWorkUnlocked(teamId);
        validateContent(request.getTitle(), request.getMeetingAt(), request.getAgenda(), request.getContent(), request.getDecisions());
        Set<UUID> attendees = validateAttendees(teamId, request.getAttendeeIds(), Set.of());
        MeetingMinute minute = meetingMinuteRepository.saveAndFlush(new MeetingMinute(teamId, userId, request.getTitle(), request.getMeetingAt(),
                request.getAgenda(), request.getContent(), request.getDecisions(), attendees,
                LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS)));
        return response(minute);
    }

    public MeetingMinuteResponse update(UUID userId, Long id, UpdateMeetingMinuteRequest request) {
        if (!request.hasChanges()) throw ApiException.invalidRequest();
        MeetingMinute minute = lockMinute(userId, id, request.getExpectedVersion());
        String title = request.getTitle() == null ? minute.getTitle() : request.getTitle();
        LocalDateTime meetingAt = request.getMeetingAt() == null ? minute.getMeetingAt() : request.getMeetingAt();
        String agenda = request.getAgenda() == null ? minute.getAgenda() : request.getAgenda();
        String content = request.getContent() == null ? minute.getContent() : request.getContent();
        String decisions = request.getDecisions() == null ? minute.getDecisions() : request.getDecisions();
        validateContent(title, meetingAt, agenda, content, decisions);
        Set<UUID> attendees = request.getAttendeeIds() == null ? Set.copyOf(minute.getAttendeeIds())
                : validateAttendees(minute.getTeamId(), request.getAttendeeIds(), minute.getAttendeeIds());
        minute.revise(title, meetingAt, agenda, content, decisions, attendees,
                LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
        meetingMinuteRepository.flush();
        return response(minute);
    }

    public void delete(UUID userId, Long id, long expectedVersion) {
        meetingMinuteRepository.delete(lockMinute(userId, id, expectedVersion));
        meetingMinuteRepository.flush();
    }

    private MeetingMinute lockMinute(UUID userId, Long id, long expectedVersion) {
        Long teamId = meetingMinuteRepository.findTeamIdById(id).orElseThrow(MeetingMinuteException::notFound);
        teamLifecycleGuard.acquireSharedTeamLock(teamId);
        MeetingMinute minute = meetingMinuteRepository.findByIdForUpdate(id).orElseThrow(MeetingMinuteException::notFound);
        membershipAccess.requireApprovedTeamMember(teamId, userId);
        teamLifecycleGuard.requireWorkUnlocked(teamId);
        if (minute.getVersion() != expectedVersion) throw MeetingMinuteException.versionConflict();
        return minute;
    }

    private void requireMember(Long teamId, UUID userId) {
        if (!teamRepository.existsById(teamId)) throw TeamException.teamNotFound();
        membershipAccess.requireApprovedTeamMember(teamId, userId);
    }

    private void validateContent(String title, LocalDateTime meetingAt, String agenda, String content, String decisions) {
        if (title == null || title.isBlank() || title.length() > 100 || meetingAt == null
                || meetingAt.getYear() < 1 || meetingAt.getYear() > 9999
                || agenda == null || agenda.length() > 5000 || content == null || content.length() > 20000
                || decisions == null || decisions.length() > 5000) {
            throw ApiException.invalidRequest();
        }
    }

    private Set<UUID> validateAttendees(Long teamId, List<UUID> requested, Set<UUID> existing) {
        if (requested == null || requested.size() > 100 || requested.stream().anyMatch(Objects::isNull)) {
            throw ApiException.invalidRequest();
        }
        Set<UUID> proposed = new HashSet<>(requested);
        if (proposed.size() != requested.size()) throw ApiException.invalidRequest();
        Set<UUID> additions = new HashSet<>(proposed);
        additions.removeAll(existing);
        if (additions.isEmpty()) return proposed;
        Set<UUID> approved = teamMembershipRepository.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED).stream()
                .map(membership -> membership.getUserId()).collect(Collectors.toSet());
        if (!approved.containsAll(additions)) throw ApiException.invalidRequest();
        return proposed;
    }

    private MeetingMinuteResponse response(MeetingMinute minute) {
        Set<UUID> userIds = new HashSet<>(minute.getAttendeeIds());
        userIds.add(minute.getAuthorId());
        Map<UUID, String> names = userRepository.findAllById(userIds).stream().collect(Collectors.toMap(User::getId, User::getName));
        List<MeetingMinuteAttendeeResponse> attendees = minute.getAttendeeIds().stream()
                .sorted(Comparator.comparing(UUID::toString))
                .map(id -> new MeetingMinuteAttendeeResponse(id, names.get(id))).toList();
        return new MeetingMinuteResponse(minute.getId(), minute.getTeamId(), minute.getAuthorId(), names.get(minute.getAuthorId()),
                minute.getTitle(), minute.getMeetingAt(), minute.getAgenda(), minute.getContent(), minute.getDecisions(),
                attendees, minute.getVersion(), minute.getCreatedAt(), minute.getUpdatedAt());
    }
}
