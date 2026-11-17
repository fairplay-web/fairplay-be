package com.fairplay.evaluation.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.evaluation.dto.response.EvaluationRoundStartBlockReason;
import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundParticipant;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.repository.EvaluationRoundParticipantRepository;
import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.evaluation.repository.MidFeedbackWorkSnapshotRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import com.fairplay.notification.NotificationEvents;
import com.fairplay.space.entity.Space;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.space.repository.SpaceRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class EvaluationRoundLifecycleService {
    private final EvaluationRoundRepository evaluationRoundRepository;
    private final EvaluationRoundParticipantRepository evaluationRoundParticipantRepository;
    private final SpaceRepository spaceRepository;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final ActivityLogService activityLogService;
    private final NotificationEvents notificationEvents;
    private final Clock clock;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final MidFeedbackWorkSnapshotRepository midFeedbackWorkSnapshotRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void closeExpiredRound(long roundId) {
        evaluationRoundRepository.findByIdForUpdate(roundId).ifPresent(round -> closeLockedRound(round, LocalDateTime.now(clock)));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void closeLockedRound(EvaluationRound round, LocalDateTime asOf) {
        if (!round.closeIfExpired(asOf) || round.getType() != EvaluationRoundType.MID
                || !round.isWorkHistoryAvailable()) return;
        List<Long> teamIds = evaluationRoundParticipantRepository.findByRoundIdOrderByUserIdAsc(round.getId()).stream()
                .map(EvaluationRoundParticipant::getTeamId).distinct().sorted().toList();
        // 마감 전에 쓰기를 시작한 트랜잭션까지 커밋한 뒤 이력을 읽는다.
        teamIds.forEach(teamLifecycleGuard::acquireExclusiveTeamLock);
        teamIds.forEach(teamId -> midFeedbackWorkSnapshotRepository.saveTeam(round.getId(), teamId, round.getClosesAt()));
        round.recordWorkSnapshot();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void openDueRound(long roundId) {
        EvaluationRound round = evaluationRoundRepository.findByIdForUpdate(roundId).orElse(null);
        if (round == null || round.getStatus() != EvaluationRoundStatus.DRAFT) return;
        // 일정 수정과 같은 잠금 순서로, 잠금 대기 후의 시각과 조건을 다시 확인한다.
        Space space = spaceRepository.findByIdForUpdate(round.getSpaceId()).orElse(null);
        if (space == null) return;
        LocalDateTime now = LocalDateTime.now(clock);
        if (now.isBefore(round.getOpensAt()) || !now.isBefore(round.getClosesAt())) return;

        List<EvaluationRoundParticipant> fixedParticipants;
        if (round.getType() == EvaluationRoundType.MID) {
            MidOpening opening = assessMidOpening(space, now);
            if (!opening.blockReasons().isEmpty()) return;
            fixedParticipants = opening.members().stream()
                    .map(member -> new EvaluationRoundParticipant(roundId, member.getUserId(), member.getTeamId()))
                    .toList();
            space.lockMembership(now);
        } else {
            EvaluationRound mid = findClosedMidWithParticipants(space.getId()).orElse(null);
            if (mid == null) return;
            fixedParticipants = evaluationRoundParticipantRepository.findByRoundIdOrderByUserIdAsc(mid.getId()).stream()
                    .map(participant -> new EvaluationRoundParticipant(roundId, participant.getUserId(), participant.getTeamId()))
                    .toList();
            // 시작 직전에 허용한 작업 쓰기가 끝난 뒤 평가를 개방한다.
            fixedParticipants.stream().map(EvaluationRoundParticipant::getTeamId).distinct().sorted()
                    .forEach(teamLifecycleGuard::acquireExclusiveTeamLock);
            now = LocalDateTime.now(clock);
            if (!now.isBefore(round.getClosesAt())) return;
        }
        evaluationRoundParticipantRepository.saveAll(fixedParticipants);
        round.open(now);
        activityLogService.record(null, "EVALUATION_ROUND_OPENED", "EVALUATION_ROUND", roundId, Map.of(),
                Map.of("status", round.getStatus().name(), "trigger", "AUTO", "openedAt", now.toString()), now);
        // 알림의 JDBC 조회에도 같은 트랜잭션의 확정 참여자가 보여야 한다.
        evaluationRoundRepository.flush();
        notificationEvents.roundOpened(roundId, space.getId());
    }

    @Transactional(readOnly = true)
    public List<EvaluationRoundStartBlockReason> startBlockReasons(EvaluationRound round, LocalDateTime asOf) {
        if (round.getStatus() != EvaluationRoundStatus.DRAFT || asOf.isBefore(round.getOpensAt())) return List.of();
        if (!asOf.isBefore(round.getClosesAt())) return List.of(EvaluationRoundStartBlockReason.SCHEDULE_EXPIRED);
        if (round.getType() == EvaluationRoundType.FINAL) {
            return findClosedMidWithParticipants(round.getSpaceId()).isEmpty()
                    ? List.of(EvaluationRoundStartBlockReason.MID_ROUND_NOT_CLOSED) : List.of();
        }
        Space space = spaceRepository.findById(round.getSpaceId()).orElseThrow();
        return assessMidOpening(space, asOf).blockReasons();
    }

    private Optional<EvaluationRound> findClosedMidWithParticipants(Long spaceId) {
        return evaluationRoundRepository.findBySpaceIdAndType(spaceId, EvaluationRoundType.MID)
                .filter(mid -> mid.getStatus() == EvaluationRoundStatus.CLOSED
                        && evaluationRoundParticipantRepository.countByRoundId(mid.getId()) > 0);
    }

    private MidOpening assessMidOpening(Space space, LocalDateTime asOf) {
        if (space.getTeamBuildingClosesAt() == null) {
            return MidOpening.blocked(EvaluationRoundStartBlockReason.TEAM_BUILDING_NOT_CONFIGURED);
        }
        if (asOf.isBefore(space.getTeamBuildingClosesAt())) {
            return MidOpening.blocked(EvaluationRoundStartBlockReason.TEAM_BUILDING_OPEN);
        }
        List<Team> currentTeams = teamRepository.findBySpaceIdOrderByCreatedAtDescIdDesc(space.getId());
        if (currentTeams.isEmpty()) return MidOpening.blocked(EvaluationRoundStartBlockReason.ROUND_PARTICIPANTS_EMPTY);
        Map<Long, List<TeamMembership>> approvedMembersByTeamId = teamMembershipRepository
                .findBySpaceIdAndStatus(space.getId(), TeamMembershipStatus.APPROVED).stream()
                .collect(Collectors.groupingBy(TeamMembership::getTeamId));
        if (currentTeams.stream().anyMatch(team -> approvedMembersByTeamId.getOrDefault(team.getId(), List.of()).size() < 2)) {
            return MidOpening.blocked(EvaluationRoundStartBlockReason.TEAM_TOO_SMALL);
        }
        List<TeamMembership> members = currentTeams.stream()
                .flatMap(team -> approvedMembersByTeamId.get(team.getId()).stream()).toList();
        return new MidOpening(members, List.of());
    }

    private record MidOpening(List<TeamMembership> members, List<EvaluationRoundStartBlockReason> blockReasons) {
        private static MidOpening blocked(EvaluationRoundStartBlockReason reason) {
            return new MidOpening(List.of(), List.of(reason));
        }
    }
}
