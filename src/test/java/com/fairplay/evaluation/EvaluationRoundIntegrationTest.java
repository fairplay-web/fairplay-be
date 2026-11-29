package com.fairplay.evaluation;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.request.UpdateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse.SubmissionStatus;
import com.fairplay.evaluation.dto.response.EvaluationRoundStartBlockReason;
import com.fairplay.evaluation.dto.response.MidFeedbackResponse;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.evaluation.service.MidFeedbackService;
import com.fairplay.evaluation.service.PeerEvaluationService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class EvaluationRoundIntegrationTest extends PostgresIntegrationTest {
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-10-03T21:00:00");

    @TestConfiguration
    static class MutableTime {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOW.toInstant(ZoneOffset.ofHours(9)), ZoneOffset.ofHours(9));
        }
    }

    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired PeerEvaluationService peerEvaluationService;
    @Autowired MidFeedbackService midFeedbackService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired AuthService authService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired MutableClock mutableClock;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired MockMvc mockMvc;
    @Autowired PlatformTransactionManager platformTransactionManager;

    @BeforeEach
    void resetClock() {
        mutableClock.set(NOW);
    }

    @Test
    @DisplayName("OPEN MID 마감을 FINAL 시작 이후로 늦추면 일정·버전·평가·감사 기록을 변경하지 않는다")
    void rejectsConflictingOpenMidClosingTimeAtomically() {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openedRound(fixture, EvaluationRoundType.MID);
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL,
                        mid.closesAt().plusHours(1), mid.closesAt().plusHours(2)));
        peerEvaluationService.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(4, 4, 4, 4), null));
        peerEvaluationService.submit(fixture.leader(), mid.id());
        List<Map<String, Object>> before = jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds ORDER BY id");
        List<Map<String, Object>> participants = jdbcTemplate.queryForList("SELECT * FROM evaluation_round_participants ORDER BY id");
        List<Map<String, Object>> responses = jdbcTemplate.queryForList("SELECT * FROM peer_evaluations ORDER BY id");
        long logs = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class);

        String code = apiCode(() -> evaluationRoundService.update(fixture.manager(), mid.id(), new UpdateEvaluationRoundRequest(
                null, finalRound.opensAt().plusSeconds(1), mid.version())));

        assertThat(code).isEqualTo("EVALUATION_SCHEDULE_CONFLICT");
        assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds ORDER BY id")).isEqualTo(before);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_round_participants ORDER BY id")).isEqualTo(participants);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM peer_evaluations ORDER BY id")).isEqualTo(responses);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class)).isEqualTo(logs);
    }

    @Test
    @DisplayName("OPEN MID 마감은 회차 순서를 유지하며 조정할 수 있고 FINAL 시작과 같은 시각도 허용한다")
    void preservesSubmissionsWhileAdjustingOpenMidWindow() {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openedRound(fixture, EvaluationRoundType.MID);
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL,
                        mid.closesAt().plusHours(1), mid.closesAt().plusHours(2)));
        peerEvaluationService.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(4, 4, 4, 4), null));
        peerEvaluationService.submit(fixture.leader(), mid.id());
        List<Map<String, Object>> participants = jdbcTemplate.queryForList("SELECT * FROM evaluation_round_participants ORDER BY id");
        List<Map<String, Object>> responses = jdbcTemplate.queryForList("SELECT * FROM peer_evaluations ORDER BY id");
        EvaluationRoundResponse current = mid;

        for (LocalDateTime closesAt : List.of(mid.closesAt().plusMinutes(30), now().plusMinutes(5), finalRound.opensAt())) {
            EvaluationRoundResponse updated = evaluationRoundService.update(fixture.manager(), mid.id(),
                    new UpdateEvaluationRoundRequest(null, closesAt, current.version()));
            assertThat(updated.status()).isEqualTo(EvaluationRoundStatus.OPEN);
            assertThat(updated.opensAt()).isEqualTo(mid.opensAt());
            assertThat(updated.closesAt()).isEqualTo(closesAt);
            assertThat(updated.version()).isEqualTo(current.version() + 1);
            current = updated;
        }
        assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_round_participants ORDER BY id")).isEqualTo(participants);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM peer_evaluations ORDER BY id")).isEqualTo(responses);
    }

    @Test
    @DisplayName("회차 목록은 MID·FINAL 마감 직전 OPEN·정각부터 CLOSED를 표시하고 저장 상태·버전을 바꾸지 않는다")
    void displaysDeadlineStatusWithoutPersistingReadChanges() throws Exception {
        for (EvaluationRoundType type : EvaluationRoundType.values()) {
            mutableClock.set(NOW);
            Fixture fixture = fixture();
            EvaluationRoundResponse opened = openedRound(fixture, type);
            List<Map<String, Object>> before = jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds ORDER BY id");
            long logs = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class);

            for (int offset : List.of(-1, 0, 1)) {
                mutableClock.set(opened.closesAt().plusNanos(offset * 1000L));
                String json = mockMvc.perform(get("/api/spaces/{id}/evaluation-rounds", fixture.space().getId())
                                .with(authenticated(fixture.leader())))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
                var response = jsonMapper.readTree(json);
                var round = StreamSupport.stream(response.spliterator(), false)
                        .filter(item -> item.get("id").asLong() == opened.id()).findFirst().orElseThrow();
                assertThat(round.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                        "id", "spaceId", "type", "status", "version", "opensAt", "closesAt", "participantCount", "mySubmissionStatus", "openedAt", "startBlockReasons");
                assertThat(round.get("status").asText()).isEqualTo(offset < 0 ? "OPEN" : "CLOSED");
                assertThat(round.get("version").asLong()).isEqualTo(opened.version());
                assertThat(round.get("participantCount").asInt()).isEqualTo(2);
                assertThat(round.get("mySubmissionStatus").asText()).isEqualTo("NOT_SUBMITTED");
                assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds ORDER BY id")).isEqualTo(before);
            }
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class)).isEqualTo(logs);
        }
    }

    @Test
    @DisplayName("기한 지난 DRAFT는 마감으로 표시하지 않으며 새 미래 일정으로 복구할 수 있다")
    void keepsExpiredDraftEditable() {
        Fixture fixture = fixture();
        closeTeamBuilding();
        EvaluationRoundResponse draft = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));
        mutableClock.set(draft.closesAt().plusSeconds(1));

        EvaluationRoundResponse listed = evaluationRoundService.list(fixture.manager(), fixture.space().getId()).get(0);

        assertThat(listed.status()).isEqualTo(EvaluationRoundStatus.DRAFT);
        assertThat(listed.version()).isEqualTo(draft.version());
        EvaluationRoundResponse updated = evaluationRoundService.update(fixture.manager(), draft.id(), new UpdateEvaluationRoundRequest(
                now().plusHours(1), now().plusHours(2), draft.version()));
        assertThat(updated.status()).isEqualTo(EvaluationRoundStatus.DRAFT);
        assertThat(updated.version()).isEqualTo(draft.version() + 1);
    }

    @Test
    @DisplayName("마감으로 표시된 저장 OPEN 회차는 기존 마감 정각부터 일정 변경과 새 제출을 거절한다")
    void rejectsWritesAtDeadlineBeforeClosingWorkerRuns() {
        for (EvaluationRoundType type : EvaluationRoundType.values()) {
            mutableClock.set(NOW);
            Fixture fixture = fixture();
            EvaluationRoundResponse opened = openedRound(fixture, type);
            mutableClock.set(opened.closesAt());
            long version = opened.version();

            assertThat(evaluationRoundService.list(fixture.manager(), fixture.space().getId()).stream()
                    .filter(round -> round.id().equals(opened.id())).findFirst().orElseThrow().status())
                    .isEqualTo(EvaluationRoundStatus.CLOSED);
            assertThat(apiCode(() -> evaluationRoundService.update(fixture.manager(), opened.id(), new UpdateEvaluationRoundRequest(
                    null, now().plusHours(1), version)))).isEqualTo("ROUND_OUTSIDE_WINDOW");
            assertThat(apiCode(() -> peerEvaluationService.submit(fixture.member(), opened.id()))).isEqualTo("ROUND_CLOSED");
            assertThat(jdbcTemplate.queryForObject("SELECT status FROM evaluation_rounds WHERE id=?", String.class, opened.id()))
                    .isEqualTo("OPEN");
        }
    }

    @Test
    @DisplayName("OPEN MID 마감과 DRAFT FINAL 시작을 동시에 수정해도 회차 순서를 깨뜨리지 않는다")
    void serializesConflictingMidAndFinalScheduleUpdates() throws Exception {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openedRound(fixture, EvaluationRoundType.MID);
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL,
                        mid.closesAt().plusHours(2), mid.closesAt().plusHours(3)));
        CyclicBarrier start = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var midUpdate = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return apiCode(() -> evaluationRoundService.update(fixture.manager(), mid.id(), new UpdateEvaluationRoundRequest(
                        null, mid.closesAt().plusHours(1), mid.version())));
            });
            var finalUpdate = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return apiCode(() -> evaluationRoundService.update(fixture.manager(), finalRound.id(), new UpdateEvaluationRoundRequest(
                        mid.closesAt().plusMinutes(30), finalRound.closesAt(), finalRound.version())));
            });
            assertThat(List.of(midUpdate.get(15, TimeUnit.SECONDS), finalUpdate.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("OK", "EVALUATION_SCHEDULE_CONFLICT");
        } finally { executor.shutdownNow(); }
        List<EvaluationRoundResponse> current = evaluationRoundService.list(fixture.manager(), fixture.space().getId());
        assertThat(current.get(0).closesAt()).isBeforeOrEqualTo(current.get(1).opensAt());
    }

    @Test
    @DisplayName("MID 개방은 승인 팀원을 고정하고 같은 팀 응답의 최종 제출을 잠근다")
    void opensMidRoundAndLocksSubmittedResponses() {
        Fixture fixture = fixture();
        closeTeamBuilding();
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));

        EvaluationRoundResponse opened = processSchedulesAndGetRound(fixture.manager(), mid.id());

        assertThat(opened.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(opened.participantCount()).isEqualTo(2);
        assertThat(peerEvaluationService.getTargets(fixture.leader(), mid.id())).extracting("targetId").containsExactly(fixture.member());

        peerEvaluationService.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(2, 4, 5, 4), "개선이 필요한 점을 구체적으로 공유했습니다."));
        var submitted = peerEvaluationService.submit(fixture.leader(), mid.id());

        assertThat(peerEvaluationService.submit(fixture.leader(), mid.id()).submittedAt()).isEqualTo(submitted.submittedAt());
        assertThat(apiCode(() -> peerEvaluationService.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(5, 5, 5, 5), null))))
                .isEqualTo("PEER_ALREADY_SUBMITTED");
        assertThat(apiCode(() -> teamService.createTeam(fixture.manager(), fixture.space().getId(), "추가 팀")))
                .isEqualTo("MEMBERSHIP_LOCKED");
    }

    @Test
    @DisplayName("평가 대상 조회는 진행 중인 저장·제출을 기다리지 않고 커밋된 저장·제출 상태를 함께 반환한다")
    void readsCommittedTargetsWithoutWaitingForSubmission() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openedRound(fixture, EvaluationRoundType.MID);
        var executor = Executors.newSingleThreadExecutor();
        try {
            // when
            var submitted = new TransactionTemplate(platformTransactionManager).execute(transaction -> {
                peerEvaluationService.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                        new SavePeerResponseRequest(new PeerScores(5, 5, 5, 5), null));
                var submission = peerEvaluationService.submit(fixture.leader(), mid.id());
                var reading = executor.submit(() -> peerEvaluationService.getTargets(fixture.leader(), mid.id()));
                try {
                    // then: 미커밋 저장·제출과 경합해도 이전의 일관된 결과를 즉시 읽는다.
                    assertThat(reading.get(5, TimeUnit.SECONDS)).singleElement().satisfies(target -> {
                        assertThat(target.targetId()).isEqualTo(fixture.member());
                        assertThat(target.hasSavedResponse()).isFalse();
                        assertThat(target.submittedAt()).isNull();
                    });
                } catch (Exception failure) {
                    throw new IllegalStateException("저장·제출 중 평가 대상 조회 실패", failure);
                }
                return submission;
            });
            assertThat(peerEvaluationService.getTargets(fixture.leader(), mid.id())).singleElement().satisfies(target -> {
                assertThat(target.targetId()).isEqualTo(fixture.member());
                assertThat(target.hasSavedResponse()).isTrue();
                assertThat(target.submittedAt()).isEqualTo(submitted.submittedAt());
            });
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("평가 대상 조회는 없는 회차·비참여자·마감 요청을 기존 오류로 거절한다")
    void preservesTargetAccessAndDeadlineErrors() {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openedRound(fixture, EvaluationRoundType.MID);

        // when / then
        assertThat(apiCode(() -> peerEvaluationService.getTargets(fixture.leader(), Long.MAX_VALUE)))
                .isEqualTo("ROUND_NOT_FOUND");
        assertThat(apiCode(() -> peerEvaluationService.getTargets(fixture.manager(), mid.id())))
                .isEqualTo("FORBIDDEN");
        mutableClock.set(mid.closesAt());
        assertThat(apiCode(() -> peerEvaluationService.getTargets(fixture.leader(), mid.id())))
                .isEqualTo("ROUND_CLOSED");
    }

    @Test
    @DisplayName("FINAL 개방은 마감된 MID 참여자 스냅샷을 그대로 복사한다")
    void finalRoundCopiesClosedMidParticipants() {
        Fixture fixture = fixture();
        closeTeamBuilding();
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));
        processSchedulesAndGetRound(fixture.manager(), mid.id());
        closeRound(mid);

        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, now(), now().plusHours(2)));
        EvaluationRoundResponse openedFinal = processSchedulesAndGetRound(fixture.manager(), finalRound.id());

        assertThat(openedFinal.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(openedFinal.participantCount()).isEqualTo(2);
        assertThat(peerEvaluationService.getTargets(fixture.member(), finalRound.id())).extracting("targetId").containsExactly(fixture.leader());
    }

    @Test
    @DisplayName("MID 초안이 있으면 팀빌딩 마감은 MID 시작 시각 이후로 변경할 수 없다")
    void rejectsTeamBuildingPeriodThatConflictsWithDraftMidRound() {
        Fixture fixture = fixture();
        LocalDateTime midOpensAt = NOW.plusDays(2);
        evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, midOpensAt, midOpensAt.plusDays(1)));
        var current = spaceService.getSpace(fixture.manager(), fixture.space().getId());

        assertThat(apiCode(() -> spaceService.updateTeamBuildingPeriod(fixture.manager(), fixture.space().getId(),
                NOW.minusHours(1), midOpensAt.plusMinutes(1), current.version())))
                .isEqualTo("EVALUATION_SCHEDULE_CONFLICT");
    }

    @Test
    @DisplayName("MID 마감 뒤 팀 전원 제출이면 본인과 관리자는 수신 평균만 조회한다")
    void returnsMidFeedbackAfterEveryTeamMemberSubmits() {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMidRound(fixture);
        peerEvaluationService.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(2, 4, 5, 4), "개선이 필요한 점을 구체적으로 공유했습니다."));
        peerEvaluationService.submit(fixture.leader(), mid.id());
        peerEvaluationService.saveResponse(fixture.member(), mid.id(), fixture.leader(),
                new SavePeerResponseRequest(new PeerScores(5, 5, 5, 5), null));
        peerEvaluationService.submit(fixture.member(), mid.id());
        closeRound(mid);

        MidFeedbackResponse ownFeedback = midFeedbackService.getFeedback(fixture.member(), fixture.team().id());
        MidFeedbackResponse managerFeedback = midFeedbackService.getFeedback(fixture.manager(), fixture.team().id());

        assertThat(ownFeedback.workSnapshotAt()).isEqualTo(mid.closesAt());
        assertThat(ownFeedback.members()).hasSize(1);
        assertThat(ownFeedback.members().getFirst().workSummary().completedWorkSharePercent()).isNull();
        assertThat(ownFeedback.members().get(0).userId()).isEqualTo(fixture.member());
        assertThat(ownFeedback.members().get(0).receivedEvaluationCount()).isEqualTo(1);
        assertThat(ownFeedback.members().get(0).averageScores().taskExecution()).isEqualByComparingTo("2.00");
        assertThat(ownFeedback.members().get(0).improvementGuidance()).hasSize(1);
        assertThat(managerFeedback.members()).extracting("userId").containsExactlyInAnyOrder(fixture.leader(), fixture.member());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("MID 작업 현황은 자동 마감과 첫 조회 모두에서 마감 전 이력을 고정한다")
    void freezesMidWorkAtDeadline(boolean schedulerFirst) {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMidRound(fixture);
        long teamId = fixture.team().id();
        LocalDateTime overdueAt = mid.closesAt().minusMinutes(5);
        List<TaskAssigneeRequest> shared = List.of(new TaskAssigneeRequest(fixture.member(), 25),
                new TaskAssigneeRequest(fixture.leader(), 75));
        long done = taskCommandService.createTask(fixture.leader(), teamId,
                new CreateTaskRequest("완료", "설명", 240, now(), overdueAt, shared)).id();
        long late = taskCommandService.createTask(fixture.leader(), teamId,
                new CreateTaskRequest("늦은 완료", "설명", 90, now(), overdueAt,
                        List.of(new TaskAssigneeRequest(fixture.member(), 100)))).id();
        var deleted = taskCommandService.createTask(fixture.leader(), teamId,
                new CreateTaskRequest("삭제 예정", "설명", 30, now(), overdueAt,
                        List.of(new TaskAssigneeRequest(fixture.member(), 100))));
        for (long taskId : List.of(done, late)) {
            deliverableCommandService.createTextDeliverable(fixture.member(), teamId, new CreateDeliverableRequest(taskId, "산출물", null, "본문"));
            setTaskStatus(fixture.member(), taskId, TaskStatus.IN_PROGRESS);
            taskCommandService.updateContribution(fixture.member(), taskId,
                    contributionUpdate(taskQueryService.getTask(fixture.member(), taskId).task().version()));
        }
        taskCommandService.updateContribution(fixture.leader(), done,
                contributionUpdate(taskQueryService.getTask(fixture.leader(), done).task().version()));
        setTaskStatus(fixture.member(), done, TaskStatus.DONE);
        submitMidPair(fixture, mid);

        mutableClock.set(mid.closesAt().plusMinutes(1));
        setTaskStatus(fixture.member(), late, TaskStatus.DONE);
        taskCommandService.deleteTask(fixture.leader(), deleted.id(), deleted.version());
        setTaskStatus(fixture.member(), done, TaskStatus.REVISING);
        taskCommandService.updateTask(fixture.leader(), done, new UpdateTaskRequest(
                taskQueryService.getTask(fixture.leader(), done).task().version(), null, null, 30, null,
                null, null, List.of(new TaskAssigneeRequest(fixture.leader(), 100)), null));
        taskCommandService.createTask(fixture.leader(), teamId,
                new CreateTaskRequest("마감 뒤 신규", "설명", 30, now(), now().plusDays(1),
                        List.of(new TaskAssigneeRequest(fixture.member(), 100))));

        if (schedulerFirst) processSchedulesAndGetRound(fixture.manager(), mid.id());
        MidFeedbackResponse first = midFeedbackService.getFeedback(fixture.member(), teamId);
        assertThat(first.asOf()).isAfter(mid.closesAt());
        assertThat(first.workSnapshotAt()).isEqualTo(mid.closesAt());
        assertThat(first.members()).singleElement().satisfies(member -> {
            assertThat(member.userId()).isEqualTo(fixture.member());
            var summary = member.workSummary();
            assertThat(summary.completedTaskCount()).isEqualTo(1);
            assertThat(summary.inProgressTaskCount()).isEqualTo(1);
            assertThat(summary.overdueTaskCount()).isEqualTo(2);
            assertThat(summary.completedWorkSharePercent()).isEqualByComparingTo("25");
        });

        processSchedulesAndGetRound(fixture.manager(), mid.id());
        var manager = midFeedbackService.getFeedback(fixture.manager(), teamId);
        assertThat(manager.members()).hasSize(2).contains(first.members().getFirst());
        assertThat(manager.members()).filteredOn(member -> member.userId().equals(fixture.leader()))
                .singleElement().satisfies(member ->
                        assertThat(member.workSummary().completedWorkSharePercent()).isEqualByComparingTo("75"));
    }

    @Test
    @DisplayName("마감 작업 이력이 없는 기존 MID는 동료 평가를 제공하고 작업 현황만 비운다")
    void returnsPeerFeedbackForLegacyRoundWithoutWorkHistory() throws Exception {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMidRound(fixture);
        submitMidPair(fixture, mid);
        jdbcTemplate.update("UPDATE evaluation_rounds SET work_history_available = FALSE WHERE id = ?", mid.id());
        closeRound(mid);

        var response = mockMvc.perform(get("/api/teams/{teamId}/mid-feedback", fixture.team().id())
                        .with(authenticated(fixture.member())))
                .andExpect(status().isOk()).andReturn().getResponse();
        var feedback = jsonMapper.readTree(response.getContentAsByteArray());
        assertThat(feedback.path("workSnapshotAt").isNull()).isTrue();
        assertThat(feedback.path("members").size()).isEqualTo(1);
        assertThat(feedback.path("members").get(0).path("workSummary").isNull()).isTrue();
        assertThat(feedback.path("members").get(0).path("receivedEvaluationCount").asInt()).isEqualTo(1);
    }

    private void setTaskStatus(UUID userId, long taskId, TaskStatus status) {
        taskCommandService.updateTask(userId, taskId, new UpdateTaskRequest(taskQueryService.getTask(userId, taskId).task().version(),
                null, null, null, null, null, status, null,
                status == TaskStatus.DONE && taskQueryService.getTask(userId, taskId).task().dueAt().isBefore(now()) ? "추가 검증으로 마감 이후 완료했습니다." : null));
    }

    private void submitMidPair(Fixture fixture, EvaluationRoundResponse mid) {
        var response = new SavePeerResponseRequest(new PeerScores(4, 4, 4, 4), null);
        peerEvaluationService.saveResponse(fixture.leader(), mid.id(), fixture.member(), response);
        peerEvaluationService.submit(fixture.leader(), mid.id());
        peerEvaluationService.saveResponse(fixture.member(), mid.id(), fixture.leader(), response);
        peerEvaluationService.submit(fixture.member(), mid.id());
    }

    @Test
    @DisplayName("MID가 마감돼도 요청 팀에 미제출자가 있으면 피드백을 제공하지 않는다")
    void rejectsMidFeedbackWhenTeamHasUnsubmittedParticipant() {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMidRound(fixture);
        peerEvaluationService.saveResponse(fixture.leader(), mid.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(4, 4, 4, 4), null));
        peerEvaluationService.submit(fixture.leader(), mid.id());
        closeRound(mid);

        assertThat(apiCode(() -> midFeedbackService.getFeedback(fixture.manager(), fixture.team().id())))
                .isEqualTo("MID_FEEDBACK_NOT_READY");
    }

    @Test
    @DisplayName("FINAL 생성이 미커밋이면 마감 이후 작업 요청은 기다린 뒤 쓰기를 거절한다")
    void blocksWorkUntilFinalCreationCommits() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(2)));
        LocalDateTime finalOpensAt = mid.closesAt().plusHours(1);
        AtomicInteger writingBackend = new AtomicInteger();
        var executor = Executors.newSingleThreadExecutor();
        try {
            // when
            var writing = new TransactionTemplate(platformTransactionManager).execute(transaction -> {
                evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                        new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, finalOpensAt, finalOpensAt.plusHours(1)));
                mutableClock.set(finalOpensAt);
                var future = executor.submit(() -> apiCode(() ->
                        new TransactionTemplate(platformTransactionManager).executeWithoutResult(writingTransaction -> {
                            writingBackend.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                            taskCommandService.createTask(fixture.leader(), fixture.team().id(), new CreateTaskRequest(
                                    "마감 이후 작업", "설명", 30, NOW, NOW.plusDays(1),
                                    List.of(new TaskAssigneeRequest(fixture.leader(), 100))));
                        })));
                awaitDatabaseLock(writingBackend);
                return future;
            });

            // then
            assertThat(writing.get(10, TimeUnit.SECONDS)).isEqualTo("TASK_WORK_CLOSED");
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM tasks WHERE team_id=?", Integer.class,
                    fixture.team().id())).isZero();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("업무 쓰기를 기다린 FINAL 생성은 지난 시작 시각을 거절하고 회차·감사 기록을 남기지 않는다")
    void rechecksFinalOpeningTimeAfterWaitingForWork() throws Exception {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(2)));
        LocalDateTime finalOpensAt = mid.closesAt().plusHours(1);
        AtomicInteger creationBackend = new AtomicInteger();
        var executor = Executors.newSingleThreadExecutor();
        try {
            // when
            var creation = new TransactionTemplate(platformTransactionManager).execute(transaction -> {
                taskCommandService.createTask(fixture.leader(), fixture.team().id(), new CreateTaskRequest(
                        "먼저 허용된 작업", "설명", 30, NOW, NOW.plusDays(1),
                        List.of(new TaskAssigneeRequest(fixture.leader(), 100))));
                var future = executor.submit(() -> apiCode(() ->
                        new TransactionTemplate(platformTransactionManager).executeWithoutResult(creationTransaction -> {
                            creationBackend.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                            evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                                    new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL,
                                            finalOpensAt, finalOpensAt.plusHours(1)));
                        })));
                awaitDatabaseLock(creationBackend);
                mutableClock.set(finalOpensAt.plusSeconds(1));
                return future;
            });

            // then
            assertThat(creation.get(10, TimeUnit.SECONDS)).isEqualTo("INVALID_ROUND_WINDOW");
            assertThat(evaluationRoundService.list(fixture.manager(), fixture.space().getId()))
                    .extracting(EvaluationRoundResponse::type).containsExactly(EvaluationRoundType.MID);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM activity_logs
                    WHERE action='EVALUATION_ROUND_CREATED' AND target_type='EVALUATION_ROUND'
                    """, Integer.class)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM tasks WHERE team_id=?", Integer.class,
                    fixture.team().id())).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("FINAL 작업 마감 뒤에는 작업과 산출물, 완료·재수정 쓰기를 막고 조회는 유지한다")
    void blocksWorkWritesAfterFinalDeadlineWhileKeepingReadsAvailable() {
        Fixture fixture = fixture();
        TaskResponse task = taskCommandService.createTask(fixture.leader(), fixture.team().id(), new CreateTaskRequest(
                "작업", "설명", 90, (NOW.plusDays(1)).minusDays(1), NOW.plusDays(1), List.of(new TaskAssigneeRequest(fixture.leader(), 100))));
        DeliverableResponse unlinked = deliverableCommandService.createTextDeliverable(fixture.leader(), fixture.team().id(),
                new CreateDeliverableRequest(null, "공통 산출물", null, "공통 산출물 본문"));
        deliverableCommandService.createTextDeliverable(fixture.leader(), fixture.team().id(),
                new CreateDeliverableRequest(task.id(), "작업 산출물", null, "작업 산출물 본문"));
        TaskResponse inProgress = taskCommandService.updateTask(fixture.leader(), task.id(), new UpdateTaskRequest(
                taskQueryService.getTask(fixture.leader(), task.id()).task().version(), null, null, null, null, null,
                TaskStatus.IN_PROGRESS, null, null));
        EvaluationRoundResponse finalRound = scheduleFinalRound(fixture);
        mutableClock.set(finalRound.opensAt().minusSeconds(1));
        TaskResponse contribution = taskQueryService.getTask(fixture.leader(), task.id()).task();
        taskCommandService.updateContribution(fixture.leader(), task.id(), contributionUpdate(contribution.version()));

        // 워커가 실행되기 전에도 예약 시작 정각부터 작업을 마감한다.
        mutableClock.set(finalRound.opensAt());
        assertThat(evaluationRoundService.list(fixture.manager(), fixture.space().getId()).getLast().status())
                .isEqualTo(EvaluationRoundStatus.DRAFT);

        assertThat(taskQueryService.getTask(fixture.leader(), task.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.WORK_PERIOD_CLOSED);
        assertThat(taskQueryService.getTasks(fixture.leader(), fixture.team().id()))
                .extracting(TaskResponse::completionBlockReason).containsExactly(CompletionBlockReason.WORK_PERIOD_CLOSED);
        assertThat(taskQueryService.getTasks(fixture.member(), fixture.team().id()))
                .extracting(TaskResponse::completionBlockReason).containsExactly(CompletionBlockReason.NOT_ASSIGNEE);
        assertThat(apiCode(() -> taskCommandService.updateTask(fixture.leader(), task.id(),
                new UpdateTaskRequest(0L, "수정", null, null, null, null, null, null, null))))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> taskCommandService.createTask(fixture.leader(), fixture.team().id(), new CreateTaskRequest(
                "새 작업", "설명", 90, (NOW.plusDays(1)).minusDays(1), NOW.plusDays(1), List.of(new TaskAssigneeRequest(fixture.leader(), 100))))))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> taskCommandService.updateContribution(fixture.leader(), task.id(), contributionUpdate(task.version()))))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> taskCommandService.deleteTask(fixture.leader(), task.id(), task.version())))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> deliverableCommandService.createTextDeliverable(fixture.leader(), fixture.team().id(),
                new CreateDeliverableRequest(null, "새 산출물", null, "새 산출물 본문"))))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> deliverableCommandService.update(fixture.member(), unlinked.id(), deliverableUpdate(unlinked.version()), null)))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> deliverableCommandService.delete(fixture.member(), unlinked.id(), unlinked.version())))
                .isEqualTo("TASK_WORK_CLOSED");
        assertThat(apiCode(() -> taskCommandService.updateTask(fixture.leader(), task.id(), new UpdateTaskRequest(
                inProgress.version(), null, null, null, null, null, TaskStatus.DONE, null, null))))
                .isEqualTo("TASK_WORK_CLOSED");
    }

    @Test
    @DisplayName("최종 평가 시작 직전에 허용된 작업 삭제는 마감 정각이 지나도 연결 산출물까지 삭제한다")
    void deletesTaskAndLinkedDeliverableWhenDeadlinePassesAfterAdmission() {
        // given
        Fixture fixture = fixture();
        TaskResponse task = taskCommandService.createTask(fixture.leader(), fixture.team().id(), new CreateTaskRequest(
                "작업", "설명", 90, NOW, NOW.plusDays(1), List.of(new TaskAssigneeRequest(fixture.leader(), 100))));
        DeliverableResponse deliverable = deliverableCommandService.createTextDeliverable(fixture.leader(), fixture.team().id(),
                new CreateDeliverableRequest(task.id(), "작업 산출물", null, "작업 산출물 본문"));
        Long version = taskQueryService.getTask(fixture.leader(), task.id()).task().version();
        EvaluationRoundResponse finalRound = scheduleFinalRound(fixture);
        mutableClock.set(finalRound.opensAt());
        mutableClock.setNextRead(finalRound.opensAt().minusNanos(1_000));

        // when
        taskCommandService.deleteTask(fixture.leader(), task.id(), version);

        // then
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tasks WHERE id=?", Long.class, task.id())).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM deliverables WHERE id=?", Long.class, deliverable.id())).isZero();
    }

    @Test
    @DisplayName("최종 평가 시작을 소급 지정할 수 없고 개방 대기 중에는 제출 마감만 연장할 수 있다")
    void keepsFinalOpeningFixedOnceWorkCloses() {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = openMidRound(fixture);
        mutableClock.set(mid.closesAt().plusSeconds(1));
        assertThat(apiCode(() -> evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), now().plusHours(1)))))
                .isEqualTo("INVALID_ROUND_WINDOW");
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, now().plusMinutes(1), now().plusHours(1)));
        assertThat(apiCode(() -> evaluationRoundService.update(fixture.manager(), finalRound.id(),
                new UpdateEvaluationRoundRequest(mid.closesAt(), finalRound.closesAt(), finalRound.version()))))
                .isEqualTo("INVALID_ROUND_WINDOW");

        // when
        mutableClock.set(finalRound.closesAt());
        LocalDateTime extendedClosesAt = now().plusHours(1);
        assertThat(apiCode(() -> evaluationRoundService.update(fixture.manager(), finalRound.id(),
                new UpdateEvaluationRoundRequest(now().plusMinutes(15), extendedClosesAt, finalRound.version()))))
                .isEqualTo("INVALID_REQUEST");
        EvaluationRoundResponse extended = evaluationRoundService.update(fixture.manager(), finalRound.id(),
                new UpdateEvaluationRoundRequest(null, extendedClosesAt, finalRound.version()));

        // then
        assertThat(extended.status()).isEqualTo(EvaluationRoundStatus.DRAFT);
        assertThat(extended.opensAt()).isEqualTo(finalRound.opensAt());
        assertThat(processSchedulesAndGetRound(fixture.manager(), finalRound.id()).status())
                .isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(peerEvaluationService.getTargets(fixture.leader(), finalRound.id())).hasSize(1);
        assertThat(apiCode(() -> taskCommandService.createTask(fixture.leader(), fixture.team().id(),
                new CreateTaskRequest("새 작업", "설명", 30, now(), now().plusDays(1),
                        List.of(new TaskAssigneeRequest(fixture.leader(), 100)))))).isEqualTo("TASK_WORK_CLOSED");
    }

    @Test
    @DisplayName("예약 시작 전에는 대기하며 지연 실행은 원래 마감과 실제 개방 시각을 기록한다")
    void opensDueRoundAfterRestartWithoutExtendingDeadline() throws Exception {
        Fixture fixture = fixture();
        EvaluationRoundResponse scheduled = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(3)));
        assertThat(processSchedulesAndGetRound(fixture.manager(), scheduled.id()).status()).isEqualTo(EvaluationRoundStatus.DRAFT);
        mutableClock.set(NOW.plusHours(2));

        EvaluationRoundResponse opened = processSchedulesAndGetRound(fixture.manager(), scheduled.id());

        assertThat(opened.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(opened.openedAt()).isEqualTo(now());
        assertThat(opened.opensAt()).isEqualTo(scheduled.opensAt());
        assertThat(opened.closesAt()).isEqualTo(scheduled.closesAt());
        assertThat(opened.startBlockReasons()).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT membership_locked_at FROM spaces WHERE id=?", LocalDateTime.class, fixture.space().getId()))
                .isEqualTo(opened.openedAt());
        assertThat(jdbcTemplate.queryForObject("SELECT actor_id FROM activity_logs WHERE action='EVALUATION_ROUND_OPENED' AND target_id=?", UUID.class, opened.id())).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT after_json->>'trigger' FROM activity_logs WHERE action='EVALUATION_ROUND_OPENED' AND target_id=?", String.class, opened.id())).isEqualTo("AUTO");
        String json = mockMvc.perform(get("/api/spaces/{id}/evaluation-rounds", fixture.space().getId())
                .with(authenticated(fixture.leader()))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(jsonMapper.readTree(json).get(0).get("openedAt").asText()).isEqualTo("2026-10-03T23:00:00");
    }

    @Test
    @DisplayName("팀이 없는 스페이스의 MID 회차는 개방을 보류하고 참여자를 확정하지 않는다")
    void keepsMidDraftWhenSpaceHasNoTeams() {
        // given
        UUID manager = user("empty-space-manager");
        Space space = spaceService.createSpace(manager, "팀 없는 공간", null, NOW.plusDays(30), NOW.plusDays(60));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusDays(1), NOW.plusHours(1), space.getVersion());
        EvaluationRoundResponse draft = evaluationRoundService.create(manager, space.getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(4)));
        closeTeamBuilding();

        // when
        EvaluationRoundResponse blocked = processSchedulesAndGetRound(manager, draft.id());

        // then
        assertThat(blocked.status()).isEqualTo(EvaluationRoundStatus.DRAFT);
        assertThat(blocked.startBlockReasons()).containsExactly(EvaluationRoundStartBlockReason.ROUND_PARTICIPANTS_EMPTY);
        assertThat(blocked.participantCount()).isZero();
        assertThat(spaceService.getSpace(manager, space.getId()).membershipLockedAt()).isNull();
    }

    @Test
    @DisplayName("1인 팀으로 시작하지 못하면 대기 사유를 제공하고 일정·팀빌딩 보완 후 자동 시작한다")
    void retriesBlockedRoundAfterTeamBuildingRecovery() {
        Fixture fixture = fixture();
        UUID extraLeader = user("extraLeader");
        UUID extraMember = user("extraMember");
        spaceMembershipRepository.save(new SpaceMembership(fixture.space().getId(), extraLeader, SpaceMemberRole.USER));
        spaceMembershipRepository.save(new SpaceMembership(fixture.space().getId(), extraMember, SpaceMemberRole.USER));
        var smallTeam = teamService.createTeam(extraLeader, fixture.space().getId(), "보완할 팀");
        EvaluationRoundResponse draft = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(4)));
        closeTeamBuilding();

        EvaluationRoundResponse blocked = processSchedulesAndGetRound(fixture.manager(), draft.id());

        assertThat(blocked.status()).isEqualTo(EvaluationRoundStatus.DRAFT);
        assertThat(blocked.startBlockReasons()).containsExactly(EvaluationRoundStartBlockReason.TEAM_TOO_SMALL);
        assertThat(blocked.participantCount()).isZero();
        assertThat(blocked.openedAt()).isNull();
        assertThat(blocked.version()).isEqualTo(draft.version());
        assertThat(spaceService.getSpace(fixture.manager(), fixture.space().getId()).membershipLockedAt()).isNull();
        evaluationRoundService.update(fixture.manager(), draft.id(), new UpdateEvaluationRoundRequest(NOW.plusHours(2), draft.closesAt(), draft.version()));
        var currentSpace = spaceService.getSpace(fixture.manager(), fixture.space().getId());
        spaceService.updateTeamBuildingPeriod(fixture.manager(), fixture.space().getId(), NOW.minusDays(1), NOW.plusHours(2), currentSpace.version());
        var application = teamApplicationService.apply(extraMember, smallTeam.id());
        teamApplicationService.decideApplication(extraLeader, application.getId(), TeamMembershipStatus.APPROVED);
        mutableClock.set(NOW.plusHours(2));

        EvaluationRoundResponse opened = processSchedulesAndGetRound(fixture.manager(), draft.id());
        assertThat(opened.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(opened.startBlockReasons()).isEmpty();
        assertThat(opened.participantCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("시작하지 못한 회차는 마감 정각 이후 개방하지 않고 일정 재설정으로 복구한다")
    void doesNotOpenExpiredScheduleAndRecoversByRescheduling() {
        Fixture fixture = fixture();
        EvaluationRoundResponse draft = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(2)));
        mutableClock.set(draft.closesAt());

        EvaluationRoundResponse expired = processSchedulesAndGetRound(fixture.manager(), draft.id());
        assertThat(expired.status()).isEqualTo(EvaluationRoundStatus.DRAFT);
        assertThat(expired.openedAt()).isNull();
        assertThat(expired.startBlockReasons()).containsExactly(EvaluationRoundStartBlockReason.SCHEDULE_EXPIRED);
        assertThat(expired.participantCount()).isZero();
        evaluationRoundService.update(fixture.manager(), draft.id(), new UpdateEvaluationRoundRequest(now(), now().plusHours(1), draft.version()));
        assertThat(processSchedulesAndGetRound(fixture.manager(), draft.id()).status()).isEqualTo(EvaluationRoundStatus.OPEN);
    }

    @Test
    @DisplayName("MID 마감과 FINAL 시작이 같으면 미제출자가 있어도 마감을 먼저 확정하고 참여자를 복사한다")
    void closesMidBeforeStartingFinalWithoutRequiringSubmissions() {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(2)));
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        closeTeamBuilding();
        processSchedulesAndGetRound(fixture.manager(), mid.id());
        mutableClock.set(mid.closesAt());

        EvaluationRoundResponse openedFinal = processSchedulesAndGetRound(fixture.manager(), finalRound.id());

        assertThat(openedFinal.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(openedFinal.participantCount()).isEqualTo(2);
        assertThat(evaluationRoundService.list(fixture.manager(), fixture.space().getId()).getFirst().status()).isEqualTo(EvaluationRoundStatus.CLOSED);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM evaluation_rounds WHERE id=?", String.class, mid.id())).isEqualTo("CLOSED");
        assertThat(jdbcTemplate.queryForList("SELECT user_id FROM evaluation_round_participants WHERE round_id=?", UUID.class, finalRound.id()))
                .containsExactlyInAnyOrder(fixture.leader(), fixture.member());
    }

    @Test
    @DisplayName("MID가 미시작이면 FINAL도 대기하고 두 회차의 기간이 지나도 뒤늦게 시작하지 않는다")
    void keepsFinalWaitingForActuallyClosedMid() {
        Fixture fixture = fixture();
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(2)));
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        mutableClock.set(mid.closesAt());
        EvaluationRoundResponse blockedFinal = processSchedulesAndGetRound(fixture.manager(), finalRound.id());
        assertThat(blockedFinal.status()).isEqualTo(EvaluationRoundStatus.DRAFT);
        assertThat(blockedFinal.startBlockReasons()).containsExactly(EvaluationRoundStartBlockReason.MID_ROUND_NOT_CLOSED);
        mutableClock.set(finalRound.closesAt());
        assertThat(processSchedulesAndGetRound(fixture.manager(), finalRound.id()).startBlockReasons())
                .containsExactly(EvaluationRoundStartBlockReason.SCHEDULE_EXPIRED);
    }

    @Test
    @DisplayName("자동 시작이 동시에 반복 실행돼도 참여자·시작 알림·시작 이력은 한 번만 생성한다")
    void opensOnceAcrossConcurrentWorkers() throws Exception {
        Fixture fixture = fixture();
        EvaluationRoundResponse draft = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(2)));
        closeTeamBuilding();
        CyclicBarrier start = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(5, TimeUnit.SECONDS); return processSchedulesAndGetRound(fixture.manager(), draft.id()); });
            var second = executor.submit(() -> { start.await(5, TimeUnit.SECONDS); return processSchedulesAndGetRound(fixture.manager(), draft.id()); });
            assertThat(first.get(15, TimeUnit.SECONDS).status()).isEqualTo(EvaluationRoundStatus.OPEN);
            assertThat(second.get(15, TimeUnit.SECONDS).status()).isEqualTo(EvaluationRoundStatus.OPEN);
        }
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM evaluation_round_participants WHERE round_id=?", Integer.class, draft.id())).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM activity_logs WHERE action='EVALUATION_ROUND_OPENED' AND target_id=?", Integer.class, draft.id())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type='EVALUATION_ROUND_OPENED' AND target_id=?", Integer.class, draft.id())).isEqualTo(2);
        assertThat(jdbcTemplate.queryForList("SELECT actor_id FROM personal_notification_outbox WHERE type='EVALUATION_ROUND_OPENED' AND target_id=?", UUID.class, draft.id())).containsOnlyNulls();
    }

    @Test
    @DisplayName("한 회차 시작의 장애는 원자적으로 취소하고 앞선 MID 마감과 다른 공간 시작을 유지한다")
    void isolatesFailedOpeningFromCommittedClosuresAndOtherSpaces() {
        Fixture first = fixture();
        Fixture second = fixture();
        closeTeamBuilding();
        EvaluationRoundResponse mid = evaluationRoundService.create(first.manager(), first.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));
        processSchedulesAndGetRound(first.manager(), mid.id());
        EvaluationRoundResponse finalRound = evaluationRoundService.create(first.manager(), first.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        EvaluationRoundResponse otherMid = evaluationRoundService.create(second.manager(), second.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, mid.closesAt(), mid.closesAt().plusHours(1)));
        jdbcTemplate.execute("CREATE FUNCTION reject_round_opening() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.id=" + finalRound.id()
                + " AND NEW.status='OPEN' THEN RAISE EXCEPTION 'simulated persistence failure'; END IF; RETURN NEW; END $$");
        jdbcTemplate.execute("CREATE TRIGGER reject_round_opening BEFORE UPDATE ON evaluation_rounds FOR EACH ROW EXECUTE FUNCTION reject_round_opening()");
        try {
            mutableClock.set(mid.closesAt());
            assertThat(processSchedulesAndGetRound(second.manager(), otherMid.id()).status()).isEqualTo(EvaluationRoundStatus.OPEN);
            assertThat(jdbcTemplate.queryForObject("SELECT status FROM evaluation_rounds WHERE id=?", String.class, mid.id())).isEqualTo("CLOSED");
            assertThat(jdbcTemplate.queryForObject("SELECT status FROM evaluation_rounds WHERE id=?", String.class, finalRound.id())).isEqualTo("DRAFT");
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM evaluation_round_participants WHERE round_id=?", Integer.class, finalRound.id())).isZero();
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM activity_logs WHERE action='EVALUATION_ROUND_OPENED' AND target_id=?", Integer.class, finalRound.id())).isZero();
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type='EVALUATION_ROUND_OPENED' AND target_id=?", Integer.class, finalRound.id())).isZero();
        } finally {
            jdbcTemplate.execute("DROP TRIGGER reject_round_opening ON evaluation_rounds");
            jdbcTemplate.execute("DROP FUNCTION reject_round_opening()");
        }
        assertThat(processSchedulesAndGetRound(first.manager(), finalRound.id()).status()).isEqualTo(EvaluationRoundStatus.OPEN);
    }

    @Test
    @DisplayName("일정 수정과 자동 시작이 경합하면 새 예약 또는 실제 개방 중 하나만 확정한다")
    void serializesScheduleUpdatesWithAutomaticOpening() throws Exception {
        Fixture fixture = fixture();
        EvaluationRoundResponse draft = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, NOW.plusHours(1), NOW.plusHours(3)));
        closeTeamBuilding();
        CyclicBarrier start = new CyclicBarrier(2);
        String updateResult;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var opening = executor.submit(() -> { start.await(5, TimeUnit.SECONDS); return processSchedulesAndGetRound(fixture.manager(), draft.id()); });
            var updating = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return apiCode(() -> evaluationRoundService.update(fixture.manager(), draft.id(), new UpdateEvaluationRoundRequest(
                        NOW.plusHours(2), NOW.plusHours(4), draft.version())));
            });
            opening.get(15, TimeUnit.SECONDS);
            updateResult = updating.get(15, TimeUnit.SECONDS);
        }
        EvaluationRoundResponse current = evaluationRoundService.list(fixture.manager(), fixture.space().getId()).getFirst();
        if (updateResult.equals("OK")) {
            assertThat(current.status()).isEqualTo(EvaluationRoundStatus.DRAFT);
            assertThat(current.opensAt()).isEqualTo(NOW.plusHours(2));
            assertThat(current.openedAt()).isNull();
            assertThat(current.participantCount()).isZero();
        } else {
            assertThat(updateResult).isEqualTo("VERSION_CONFLICT");
            assertThat(current.status()).isEqualTo(EvaluationRoundStatus.OPEN);
            assertThat(current.opensAt()).isEqualTo(draft.opensAt());
            assertThat(current.closesAt()).isEqualTo(draft.closesAt());
            assertThat(current.participantCount()).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("실제 개방 시각을 알 수 없는 기존 회차는 null을 유지하고 OPEN 상태로 조회한다")
    void preservesUnknownLegacyOpeningTime() {
        Fixture fixture = fixture();
        EvaluationRoundResponse opened = openedRound(fixture, EvaluationRoundType.MID);
        jdbcTemplate.update("UPDATE evaluation_rounds SET opened_at=null WHERE id=?", opened.id());

        EvaluationRoundResponse current = evaluationRoundService.list(fixture.manager(), fixture.space().getId()).getFirst();

        assertThat(current.status()).isEqualTo(EvaluationRoundStatus.OPEN);
        assertThat(current.openedAt()).isNull();
        assertThat(current.startBlockReasons()).isEmpty();
        assertThat(processSchedulesAndGetRound(fixture.manager(), opened.id()).openedAt()).isNull();
    }

    @Test
    @DisplayName("회차 목록은 비참여 관리자와 참여자의 제출 전후 상태를 구분한다")
    void distinguishesParticipationAndSubmissionStatus() {
        // given
        Fixture fixture = fixture();
        EvaluationRoundResponse opened = openedRound(fixture, EvaluationRoundType.MID);

        // when
        EvaluationRoundResponse managerView = evaluationRoundService.list(fixture.manager(), fixture.space().getId())
                .getFirst();
        EvaluationRoundResponse beforeSubmission = evaluationRoundService.list(fixture.leader(), fixture.space().getId())
                .getFirst();
        peerEvaluationService.saveResponse(fixture.leader(), opened.id(), fixture.member(),
                new SavePeerResponseRequest(new PeerScores(4, 4, 4, 4), null));
        peerEvaluationService.submit(fixture.leader(), opened.id());
        EvaluationRoundResponse afterSubmission = evaluationRoundService.list(fixture.leader(), fixture.space().getId())
                .getFirst();

        // then
        assertThat(managerView.mySubmissionStatus()).isEqualTo(SubmissionStatus.NOT_PARTICIPATING);
        assertThat(beforeSubmission.mySubmissionStatus()).isEqualTo(SubmissionStatus.NOT_SUBMITTED);
        assertThat(afterSubmission.mySubmissionStatus()).isEqualTo(SubmissionStatus.SUBMITTED);
        assertThat(afterSubmission.participantCount()).isEqualTo(2);
    }

    private void awaitDatabaseLock(AtomicInteger backendPid) {
        await().atMost(Duration.ofSeconds(5)).until(() -> backendPid.get() > 0
                && Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                        "SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, backendPid.get())));
    }

    private Fixture fixture() {
        UUID manager = user("manager");
        UUID leader = user("leader");
        UUID member = user("member");
        Space space = spaceService.createSpace(manager, "공간", null, NOW.plusDays(30), NOW.plusDays(60));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusDays(1), NOW.plusHours(1), space.getVersion());
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), leader, SpaceMemberRole.USER));
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        TeamDetailResponse team = teamService.createTeam(leader, space.getId(), "팀");
        TeamMembership application = teamApplicationService.apply(member, team.id());
        teamApplicationService.decideApplication(leader, application.getId(), TeamMembershipStatus.APPROVED);
        return new Fixture(manager, leader, member, space, team);
    }

    private UUID user(String subject) {
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private void closeTeamBuilding() { mutableClock.set(NOW.plusHours(1)); }

    private EvaluationRoundResponse openMidRound(Fixture fixture) {
        closeTeamBuilding();
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));
        processSchedulesAndGetRound(fixture.manager(), mid.id());
        return mid;
    }

    private EvaluationRoundResponse openedRound(Fixture fixture, EvaluationRoundType type) {
        closeTeamBuilding();
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));
        EvaluationRoundResponse openedMid = processSchedulesAndGetRound(fixture.manager(), mid.id());
        if (type == EvaluationRoundType.MID) return openedMid;
        mutableClock.set(mid.closesAt());
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, now(), now().plusHours(1)));
        return processSchedulesAndGetRound(fixture.manager(), finalRound.id());
    }

    private RequestPostProcessor authenticated(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private EvaluationRoundResponse scheduleFinalRound(Fixture fixture) {
        LocalDateTime midOpensAt = NOW.plusHours(2);
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, midOpensAt, midOpensAt.plusHours(1)));
        return evaluationRoundService.create(fixture.manager(), fixture.space().getId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
    }

    private void closeRound(EvaluationRoundResponse round) { mutableClock.set(round.closesAt()); }
    private LocalDateTime now() { return LocalDateTime.now(mutableClock); }

    private UpdateTaskContributionRequest contributionUpdate(Long version) {
        UpdateTaskContributionRequest request = new UpdateTaskContributionRequest();
        request.setExpectedVersion(version);
        request.setContributionDescription("기여 내용을 충분히 작성했습니다.");
        return request;
    }

    private UpdateDeliverableRequest deliverableUpdate(Long version) {
        try {
            return jsonMapper.readValue("{\"expectedVersion\":" + version
                    + ",\"description\":\"수정한 산출물 설명입니다.\"}", UpdateDeliverableRequest.class);
        } catch (JacksonException exception) {
            throw new IllegalStateException(exception);
        }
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

    private static final class MutableClock extends Clock {
        private volatile Instant currentInstant;
        private final ThreadLocal<Instant> nextInstant = new ThreadLocal<>();
        private final ZoneId zone;

        private MutableClock(Instant currentInstant, ZoneId zone) {
            this.currentInstant = currentInstant;
            this.zone = zone;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(currentInstant, zone);
        }

        @Override
        public Instant instant() {
            Instant nextRead = nextInstant.get();
            if (nextRead != null) {
                nextInstant.remove();
                return nextRead;
            }
            return currentInstant;
        }

        private void set(LocalDateTime time) {
            nextInstant.remove();
            currentInstant = time.toInstant(ZoneOffset.ofHours(9));
        }

        private void setNextRead(LocalDateTime time) {
            nextInstant.set(time.toInstant(ZoneOffset.ofHours(9)));
        }
    }
}
