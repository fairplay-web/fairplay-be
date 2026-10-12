package com.fairplay.evaluation;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.service.TaskService;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class EvaluationRoundIntegrationTest extends PostgresIntegrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-10-03T12:00:00Z");

    @TestConfiguration
    static class FixedTime {
        @Bean
        @Primary
        Clock testClock() {
            return Clock.fixed(Instant.parse("2026-10-03T12:00:00Z"), ZoneOffset.UTC);
        }
    }

    @Autowired EvaluationRoundService rounds;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired AuthService auth;
    @Autowired SpaceRepository spaceRepository;
    @Autowired SpaceMembershipRepository memberships;
    @Autowired JdbcTemplate jdbc;
    @Autowired TaskService tasks;

    @Test
    @DisplayName("MID 개방은 승인 팀원을 고정하고 같은 팀 응답의 최종 제출을 잠근다")
    void opensMidRoundAndLocksSubmittedResponses() {
        Fixture fixture = fixture();
        closeTeamBuilding(fixture.space().getId());
        EvaluationRoundResponse mid = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW, NOW.plusHours(1)));

        EvaluationRoundResponse opened = rounds.open(fixture.manager(), mid.id());

        assertThat(opened.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(opened.participantCount()).isEqualTo(2);
        assertThat(spaceRepository.findById(fixture.space().getId()).orElseThrow().getMembershipLockedAt()).isEqualTo(NOW);
        assertThat(rounds.getTargets(fixture.leader(), mid.id())).extracting("targetId").containsExactly(fixture.member());

        rounds.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(2, 4, 5, 4), "개선이 필요한 점을 구체적으로 공유했습니다."));
        var submitted = rounds.submit(fixture.leader(), mid.id());

        assertThat(rounds.submit(fixture.leader(), mid.id()).submittedAt()).isEqualTo(submitted.submittedAt());
        assertThat(apiCode(() -> rounds.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(5, 5, 5, 5), null))))
                .isEqualTo("PEER_ALREADY_SUBMITTED");
        assertThat(apiCode(() -> teams.createTeam(fixture.manager(), fixture.space().getId(), "추가 팀")))
                .isEqualTo("MEMBERSHIP_LOCKED");
    }

    @Test
    @DisplayName("FINAL 개방은 마감된 MID 참여자 스냅샷을 그대로 복사한다")
    void finalRoundCopiesClosedMidParticipants() {
        Fixture fixture = fixture();
        closeTeamBuilding(fixture.space().getId());
        EvaluationRoundResponse mid = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW, NOW.plusHours(1)));
        rounds.open(fixture.manager(), mid.id());
        jdbc.update("UPDATE evaluation_rounds SET status = 'CLOSED', opens_at = ?, closes_at = ? WHERE id = ?",
                NOW.minusHours(1), NOW, mid.id());

        EvaluationRoundResponse finalRound = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, NOW, NOW.plusHours(2)));
        EvaluationRoundResponse openedFinal = rounds.open(fixture.manager(), finalRound.id());

        assertThat(openedFinal.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(openedFinal.participantCount()).isEqualTo(2);
        assertThat(rounds.getTargets(fixture.member(), finalRound.id())).extracting("targetId").containsExactly(fixture.leader());
    }

    @Test
    @DisplayName("MID 초안이 있으면 팀빌딩 마감은 MID 시작 시각 이후로 변경할 수 없다")
    void rejectsTeamBuildingPeriodThatConflictsWithDraftMidRound() {
        Fixture fixture = fixture();
        OffsetDateTime midOpensAt = NOW.plusDays(2);
        rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, midOpensAt, midOpensAt.plusDays(1)));
        Space current = spaceRepository.findById(fixture.space().getId()).orElseThrow();

        assertThat(apiCode(() -> spaces.updateTeamBuildingPeriod(fixture.manager(), fixture.space().getId(),
                NOW.minusHours(1), midOpensAt.plusMinutes(1), current.getVersion())))
                .isEqualTo("EVALUATION_SCHEDULE_CONFLICT");
    }

    @Test
    @DisplayName("FINAL 작업 마감 뒤에는 작업 쓰기를 막고 기존 작업 조회에는 마감 안내를 제공한다")
    void closesTaskWritesAfterFinalDeadlineWhileKeepingReadsAvailable() {
        Fixture fixture = fixture();
        TaskResponse task = tasks.createTask(fixture.leader(), fixture.team().id(), new CreateTaskRequest(
                "작업", "설명", 3, NOW.plusDays(1), List.of(new TaskAssigneeRequest(fixture.leader(), 100)), fixture.member()));
        OffsetDateTime midOpensAt = NOW.plusHours(1);
        EvaluationRoundResponse mid = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, midOpensAt, midOpensAt.plusHours(1)));
        EvaluationRoundResponse finalRound = rounds.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        jdbc.update("UPDATE evaluation_rounds SET opens_at = ?, closes_at = ? WHERE id = ?", NOW.minusHours(1), NOW, finalRound.id());

        assertThat(tasks.getTask(fixture.leader(), task.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.WORK_PERIOD_CLOSED);
        assertThat(apiCode(() -> tasks.updateTask(fixture.leader(), task.id(),
                new UpdateTaskRequest(0L, "수정", null, null, null, null, null, null))))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> tasks.createTask(fixture.leader(), fixture.team().id(), new CreateTaskRequest(
                "새 작업", "설명", 3, NOW.plusDays(1), List.of(new TaskAssigneeRequest(fixture.leader(), 100)), fixture.member()))))
                .isEqualTo("TASK_WORK_CLOSED");
    }

    private Fixture fixture() {
        UUID manager = user("manager");
        UUID leader = user("leader");
        UUID member = user("member");
        Space space = spaces.createSpace(manager, "공간", null, NOW.plusDays(30), NOW.plusDays(60));
        jdbc.update("UPDATE spaces SET team_building_opens_at = ?, team_building_closes_at = ? WHERE id = ?",
                NOW.minusDays(1), NOW.plusDays(1), space.getId());
        memberships.save(new SpaceMembership(space.getId(), leader, SpaceMemberRole.USER));
        memberships.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        TeamDetailResponse team = teams.createTeam(leader, space.getId(), "팀");
        TeamMembership application = teams.apply(member, team.id());
        teams.decideApplication(leader, application.getId(), TeamMembershipStatus.APPROVED);
        return new Fixture(manager, leader, member, space, team);
    }

    private UUID user(String subject) {
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private void closeTeamBuilding(Long spaceId) {
        jdbc.update("UPDATE spaces SET team_building_closes_at = ? WHERE id = ?", NOW, spaceId);
    }

    private String apiCode(ThrowingCall call) {
        try {
            call.run();
            return "OK";
        } catch (ApiException exception) {
            return exception.getCode();
        }
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run();
    }

    private record Fixture(UUID manager, UUID leader, UUID member, Space space, TeamDetailResponse team) {
    }
}
