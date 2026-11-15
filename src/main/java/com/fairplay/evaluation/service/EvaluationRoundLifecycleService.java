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
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.space.repository.SpaceRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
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
        if (now.isBefore(round.getOpensAt()) || !startBlockReasons(round, now).isEmpty()) return;

        List<EvaluationRoundParticipant> fixedParticipants;
        if (round.getType() == EvaluationRoundType.MID) {
            fixedParticipants = teamRepository.findBySpaceIdOrderByCreatedAtDescIdDesc(space.getId()).stream()
                    .flatMap(team -> teamMembershipRepository.findByTeamIdAndStatus(team.getId(), TeamMembershipStatus.APPROVED)
                            .stream().map(member -> new EvaluationRoundParticipant(roundId, member.getUserId(), team.getId())))
                    .toList();
            space.lockMembership(now);
        } else {
            EvaluationRound mid = evaluationRoundRepository.findBySpaceIdAndType(space.getId(), EvaluationRoundType.MID).orElseThrow();
            fixedParticipants = evaluationRoundParticipantRepository.findByRoundIdOrderByUserIdAsc(mid.getId()).stream()
                    .map(participant -> new EvaluationRoundParticipant(roundId, participant.getUserId(), participant.getTeamId()))
                    .toList();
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
            EvaluationRound mid = evaluationRoundRepository.findBySpaceIdAndType(round.getSpaceId(), EvaluationRoundType.MID).orElse(null);
            return mid == null || mid.getStatus() != EvaluationRoundStatus.CLOSED || evaluationRoundParticipantRepository.countByRoundId(mid.getId()) == 0
                    ? List.of(EvaluationRoundStartBlockReason.MID_ROUND_NOT_CLOSED) : List.of();
        }
        Space space = spaceRepository.findById(round.getSpaceId()).orElseThrow();
        if (space.getTeamBuildingClosesAt() == null) return List.of(EvaluationRoundStartBlockReason.TEAM_BUILDING_NOT_CONFIGURED);
        if (asOf.isBefore(space.getTeamBuildingClosesAt())) return List.of(EvaluationRoundStartBlockReason.TEAM_BUILDING_OPEN);
        var currentTeams = teamRepository.findBySpaceIdOrderByCreatedAtDescIdDesc(space.getId());
        if (currentTeams.isEmpty()) return List.of(EvaluationRoundStartBlockReason.ROUND_PARTICIPANTS_EMPTY);
        if (currentTeams.stream().anyMatch(team -> teamMembershipRepository.findByTeamIdAndStatus(team.getId(), TeamMembershipStatus.APPROVED).size() < 2)) {
            return List.of(EvaluationRoundStartBlockReason.TEAM_TOO_SMALL);
        }
        return List.of();
    }
}
