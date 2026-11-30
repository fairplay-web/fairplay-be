package com.fairplay.task;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.request.UpdateEvaluationRoundRequest;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.evaluation.service.PeerEvaluationService;
import com.fairplay.notification.NotificationService;
import com.fairplay.notification.NotificationWorker;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.response.MyTaskSummaryResponse;
import com.fairplay.task.dto.response.MyTodoResponse;
import com.fairplay.task.dto.response.MyTodoType;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.MyTaskService;
import com.fairplay.task.service.MyTodoService;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class MyTodoIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-27T03:00:00Z");
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired MockMvc mockMvc;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TaskCommandService taskCommandService;
    @Autowired MyTaskService myTaskService;
    @Autowired MyTodoService myTodoService;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired PeerEvaluationService peerEvaluationService;
    @Autowired NotificationWorker notificationWorker;
    @Autowired NotificationService notificationService;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @MockitoBean Clock clock;
    UUID manager, leader, member, colleague, outsider;
    Fixture fixture;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        manager = user("관리자");
        leader = user("리더");
        member = user("팀원");
        colleague = user("동료");
        outsider = user("비참여자");
        fixture = fixture("첫 공간");
    }

    @Test
    @DisplayName("전체 스페이스 작업과 MID·FINAL을 통합 정렬하고 같은 숫자 ID도 구분해 페이지 처리한다")
    void mergesBeforePaginationAndKeepsTypedIdentity() {
        Fixture another = fixture("두 번째 공간");
        Fixture third = fixture("세 번째 공간");
        LocalDateTime deadline = now().plusDays(5);
        long firstTask = task(fixture, "첫 작업", deadline);
        long secondTask = task(another, "진행 작업", deadline);
        jdbcTemplate.update("UPDATE tasks SET status='IN_PROGRESS' WHERE id=?", secondTask);
        long revising = task(third, "수정 작업", deadline.plusDays(1));
        jdbcTemplate.update("UPDATE tasks SET status='REVISING' WHERE id=?", revising);
        long done = task(fixture, "완료", deadline);
        jdbcTemplate.update("UPDATE tasks SET status='DONE',completed_at=? WHERE id=?", now(), done);
        long mid = seedRound(fixture, firstTask, "MID", "OPEN", deadline);
        long finalRound = seedRound(another, secondTask, "FINAL", "OPEN", deadline);

        var firstPage = myTodoService.list(member, 0, 100);
        List<MyTodoResponse> result = firstPage.items();
        assertThat(firstPage.totalCount()).isEqualTo(5);
        assertThat(result).extracting(MyTodoResponse::type).containsExactly(
                MyTodoType.TASK, MyTodoType.TASK, MyTodoType.PEER_EVALUATION,
                MyTodoType.PEER_EVALUATION, MyTodoType.TASK);
        assertThat(result).extracting(MyTodoResponse::id)
                .containsExactly(firstTask, secondTask, mid, finalRound, revising);
        assertThat(result).extracting(MyTodoResponse::spaceId)
                .containsExactly(fixture.spaceId(), another.spaceId(), fixture.spaceId(), another.spaceId(), third.spaceId());
        assertThat(result.getFirst().task()).isEqualTo(new MyTaskSummaryResponse(
                firstTask, fixture.spaceId(), "첫 공간", fixture.teamId(), "첫 공간 팀", "첫 작업",
                TaskStatus.TODO, deadline.minusDays(1), deadline, false, 100, List.of()));
        assertThat(result.get(1).task().status()).isEqualTo(TaskStatus.IN_PROGRESS);
        assertThat(result.getLast().task().status()).isEqualTo(TaskStatus.REVISING);
        assertThat(result.get(2).evaluation().roundType()).isEqualTo(EvaluationRoundType.MID);
        assertThat(result.get(2).evaluation().opensAt()).isEqualTo(now().minusDays(2));
        assertThat(result.get(3).evaluation().roundType()).isEqualTo(EvaluationRoundType.FINAL);
        assertThat(myTodoService.list(member, 1, 2).items()).containsExactlyElementsOf(result.subList(2, 4));
        assertThat(myTodoService.list(member, 2, 2).items()).containsExactly(result.getLast());
        assertThat(myTodoService.list(member, Integer.MAX_VALUE, 100).items()).isEmpty();
        for (int page : List.of(0, 1, 2, 3, Integer.MAX_VALUE)) {
            assertThat(myTodoService.list(member, page, 2).totalCount()).isEqualTo(5);
        }
        assertThat(myTaskService.list(member, 0, 100)).containsExactly(
                result.get(0).task(), result.get(1).task(), result.getLast().task());
    }

    @Test
    @DisplayName("평가는 실제 OPEN과 마감 직전만 표시하고 GET은 마감 상태·버전·감사를 변경하지 않는다")
    void excludesDraftClosedAndExpiredWithoutClosingRounds() {
        long roundId = openMid();
        var before = jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds WHERE id=?", roundId);
        long activityCount = count("activity_logs");
        when(clock.instant()).thenReturn(NOW.plusSeconds(2 * 86400 + 7200 - 1));
        assertThat(myTodoService.list(member, 0, 20).totalCount()).isEqualTo(1);
        assertThat(myTodoService.list(member, 0, 20).items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(roundId);
            assertThat(item.isOverdue()).isFalse();
        });
        when(clock.instant()).thenReturn(NOW.plusSeconds(2 * 86400 + 7200));
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
        assertThat(myTodoService.list(member, 0, 20).totalCount()).isZero();
        when(clock.instant()).thenReturn(NOW.plusSeconds(2 * 86400 + 7201));
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
        assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds WHERE id=?", roundId)).isEqualTo(before);
        assertThat(count("activity_logs")).isEqualTo(activityCount);
        jdbcTemplate.update("UPDATE evaluation_rounds SET status='DRAFT',closes_at=? WHERE id=?", now().plusDays(1), roundId);
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
        jdbcTemplate.update("UPDATE evaluation_rounds SET status='CLOSED' WHERE id=?", roundId);
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
    }

    @Test
    @DisplayName("일부·전체 임시 저장과 알림 읽음 뒤에도 남고 본인 최종 제출 후에만 제외한다")
    void keepsDraftResponsesUntilFinalSubmission() {
        long roundId = openMid();
        var request = new SavePeerResponseRequest(new PeerScores(3, 3, 3, 3), null);
        peerEvaluationService.saveResponse(member, roundId, leader, request);
        assertThat(myTodoService.list(member, 0, 20).items()).hasSize(1);
        peerEvaluationService.saveResponse(member, roundId, colleague, request);
        notificationWorker.deliverPending();
        notificationService.readAll(member);
        assertThat(notificationService.unreadCount(member)).isZero();
        assertThat(myTodoService.list(member, 0, 20).items()).hasSize(1);
        peerEvaluationService.submit(member, roundId);
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
        assertThat(myTodoService.list(member, 0, 20).totalCount()).isZero();
        assertThat(myTodoService.list(leader, 0, 20).items()).hasSize(1);
        assertThat(myTodoService.list(leader, 0, 20).totalCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("현재 스페이스 접근과 본인 고정 참여로 조회하고 MANAGER와 현재 팀 소속만으로 평가를 추가하지 않는다")
    void scopesEvaluationsToCurrentAccessAndFixedParticipant() {
        long roundId = openMid();
        assertThat(myTodoService.list(manager, 0, 20).items()).isEmpty();
        assertThat(myTodoService.list(outsider, 0, 20).items()).isEmpty();
        jdbcTemplate.update("DELETE FROM team_memberships WHERE user_id=? AND team_id=?", member, fixture.teamId());
        assertThat(myTodoService.list(member, 0, 20).items()).singleElement()
                .satisfies(item -> assertThat(item.teamId()).isEqualTo(fixture.teamId()));
        jdbcTemplate.update("DELETE FROM space_memberships WHERE user_id=? AND space_id=?", member, fixture.spaceId());
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
        assertThat(myTodoService.list(member, 0, 20).totalCount()).isZero();
        spaceMembershipRepository.save(new SpaceMembership(fixture.spaceId(), member, SpaceMemberRole.USER));
        assertThat(myTodoService.list(member, 0, 20).items()).hasSize(1);
        jdbcTemplate.update("DELETE FROM evaluation_round_participants WHERE round_id=? AND user_id=?", roundId, member);
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
    }

    @Test
    @DisplayName("평가 마감 일정 변경은 다음 목록의 마감·정렬·포함 여부에 반영한다")
    void followsChangedClosingTime() {
        long taskId = task(fixture, "먼저 처리할 작업", now().plusDays(2).plusHours(3));
        long roundId = openMid();
        var opened = evaluationRoundService.list(member, fixture.spaceId()).getFirst();
        assertThat(myTodoService.list(member, 0, 20).items()).extracting(MyTodoResponse::id).containsExactly(roundId, taskId);
        var extended = evaluationRoundService.update(manager, roundId,
                new UpdateEvaluationRoundRequest(null, now().plusHours(5), opened.version()));
        assertThat(myTodoService.list(member, 0, 20).items()).extracting(MyTodoResponse::id).containsExactly(taskId, roundId);
        assertThat(myTodoService.list(member, 0, 20).items().getLast().evaluation().closesAt()).isEqualTo(extended.closesAt());
        evaluationRoundService.update(manager, roundId, new UpdateEvaluationRoundRequest(null, now().plusHours(1), extended.version()));
        when(clock.instant()).thenReturn(NOW.plusSeconds(2 * 86400 + 3600));
        assertThat(myTodoService.list(member, 0, 20).items()).extracting(MyTodoResponse::type).containsExactly(MyTodoType.TASK);
    }

    @Test
    @DisplayName("작업 완료·재수정과 제한 안내를 유지하고 원본 삭제는 통합 목록에서 제거한다")
    void preservesTaskLifecycleAndRestrictions() {
        long taskId = task(fixture, "작업", now().minusHours(1));
        seedRound(fixture, 900001L, "FINAL", "DRAFT", now().plusHours(1));
        jdbcTemplate.update("UPDATE evaluation_rounds SET opens_at=? WHERE id=?", now().plusSeconds(1), 900001L);
        assertThat(myTodoService.list(member, 0, 20).items().getFirst().task().workRestrictionReasons()).isEmpty();
        jdbcTemplate.update("UPDATE evaluation_rounds SET opens_at=? WHERE id=?", now(), 900001L);
        var item = myTodoService.list(member, 0, 20).items().getFirst();
        assertThat(item.isOverdue()).isTrue();
        assertThat(item.task().workRestrictionReasons()).containsExactly("TASK_WORK_CLOSED");
        assertThat(item.task()).isEqualTo(myTaskService.list(member, 0, 20).getFirst());
        jdbcTemplate.update("UPDATE tasks SET status='DONE',completed_at=? WHERE id=?", now(), taskId);
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
        jdbcTemplate.update("UPDATE tasks SET status='REVISING',completed_at=NULL WHERE id=?", taskId);
        assertThat(myTodoService.list(member, 0, 20).items()).hasSize(1);
        jdbcTemplate.update("DELETE FROM tasks WHERE id=?", taskId);
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
        jdbcTemplate.update("DELETE FROM evaluation_rounds WHERE id=?", 900001L);
        assertThat(myTodoService.list(member, 0, 20).items()).isEmpty();
    }

    @Test
    @DisplayName("HTTP는 세션 본인·요청 검증·종류별 null·기존 작업 전용 JSON 계약을 유지한다")
    void exposesTypedHttpContractWithoutChangingTaskEndpoint() throws Exception {
        long taskId = task(fixture, "작업", now().plusDays(4));
        long roundId = openMid();
        mockMvc.perform(get("/api/me/todos")).andExpect(status().isUnauthorized());
        for (String invalid : List.of("-1", "abc", "2147483648")) {
            mockMvc.perform(get("/api/me/todos").with(as(member)).param("page", invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        for (String invalid : List.of("0", "101", "abc")) {
            mockMvc.perform(get("/api/me/todos").with(as(member)).param("size", invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(get("/api/me/todos").with(as(member)).param("userId", manager.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.totalCount").value(2))
                .andExpect(jsonPath("$.items[0].type").value("PEER_EVALUATION"))
                .andExpect(jsonPath("$.items[0].id").value(roundId))
                .andExpect(jsonPath("$.items[0].evaluation.roundId").value(roundId))
                .andExpect(jsonPath("$.items[0].evaluation.roundType").value("MID"))
                .andExpect(jsonPath("$.items[0].task").value(nullValue()))
                .andExpect(jsonPath("$.items[0].isOverdue").value(false))
                .andExpect(jsonPath("$.items[0].evaluation.scores").doesNotExist())
                .andExpect(jsonPath("$.items[1].type").value("TASK"))
                .andExpect(jsonPath("$.items[1].task.taskId").value(taskId))
                .andExpect(jsonPath("$.items[1].evaluation").value(nullValue()));
        mockMvc.perform(get("/api/me/todos").with(as(member)).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.totalCount").value(2));
        mockMvc.perform(get("/api/me/todos").with(as(member)).param("page", "2147483647"))
                .andExpect(status().isOk()).andExpect(content().json("{\"items\":[],\"totalCount\":2}"));
        mockMvc.perform(get("/api/me/tasks").with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].taskId").value(taskId))
                .andExpect(jsonPath("$[0].type").doesNotExist());
        mockMvc.perform(get("/api/me/todos").with(as(manager)))
                .andExpect(status().isOk()).andExpect(content().json("{\"items\":[],\"totalCount\":0}"));
    }

    @Test
    @DisplayName("작업과 평가의 동시 변경 중에도 단일 읽기 시점의 조합을 반환하며 조회로 데이터를 쓰지 않는다")
    void readsOneSnapshotAcrossTasksAndEvaluations() throws Exception {
        long taskId = task(fixture, "기준0", now().plusDays(4));
        long roundId = openMid();
        LocalDateTime deadline = now().plusHours(2);
        var before = jdbcTemplate.queryForList("SELECT version,status FROM tasks WHERE id=?", taskId);
        long activityCount = count("activity_logs");
        long outboxCount = count("personal_notification_outbox");
        var start = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var writer = executor.submit(() -> {
                try { start.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException exception) { throw new RuntimeException(exception); }
                for (int iteration = 1; iteration <= 60; iteration++) {
                    int revision = iteration;
                    new TransactionTemplate(platformTransactionManager).executeWithoutResult(status -> {
                        jdbcTemplate.update("UPDATE tasks SET title=? WHERE id=?", "기준" + revision, taskId);
                        jdbcTemplate.update("UPDATE evaluation_rounds SET closes_at=? WHERE id=?", deadline.plusSeconds(revision), roundId);
                    });
                }
            });
            start.countDown();
            for (int read = 0; read < 60; read++) {
                List<MyTodoResponse> result = myTodoService.list(member, 0, 20).items();
                MyTodoResponse task = result.stream().filter(item -> item.type() == MyTodoType.TASK).findFirst().orElseThrow();
                MyTodoResponse evaluation = result.stream().filter(item -> item.type() == MyTodoType.PEER_EVALUATION).findFirst().orElseThrow();
                int revision = Integer.parseInt(task.title().substring(2));
                assertThat(evaluation.dueAt()).isEqualTo(deadline.plusSeconds(revision));
            }
            writer.get(15, TimeUnit.SECONDS);
        }
        assertThat(jdbcTemplate.queryForList("SELECT version,status FROM tasks WHERE id=?", taskId)).isEqualTo(before);
        assertThat(count("activity_logs")).isEqualTo(activityCount);
        assertThat(count("personal_notification_outbox")).isEqualTo(outboxCount);
        assertThat(count("peer_evaluations")).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT submitted_at FROM evaluation_round_participants WHERE round_id=? AND user_id=?",
                Object.class, roundId, member)).isNull();
    }

    @Test
    @DisplayName("작업 완료·담당 제외와 평가 최종 제출은 동일 조건의 전체 개수에 즉시 반영한다")
    void countsCurrentWorkAndUnsubmittedEvaluations() {
        long taskId = task(fixture, "본인 담당", now().plusDays(4));
        long removedTaskId = task(fixture, "담당 제외 예정", now().plusDays(4));
        long roundId = openMid();
        assertThat(myTodoService.list(member, 0, 1).totalCount()).isEqualTo(3);
        jdbcTemplate.update("UPDATE tasks SET status='DONE',completed_at=? WHERE id=?", now(), taskId);
        assertThat(myTodoService.list(member, 0, 1).totalCount()).isEqualTo(2);
        jdbcTemplate.update("UPDATE tasks SET status='REVISING',completed_at=NULL WHERE id=?", taskId);
        assertThat(myTodoService.list(member, 0, 1).totalCount()).isEqualTo(3);
        jdbcTemplate.update("DELETE FROM task_assignments WHERE task_id=? AND user_id=?", removedTaskId, member);
        assertThat(myTodoService.list(member, 0, 1).totalCount()).isEqualTo(2);
        for (UUID target : List.of(leader, colleague)) {
            peerEvaluationService.saveResponse(member, roundId, target,
                    new SavePeerResponseRequest(new PeerScores(3, 3, 3, 3), null));
        }
        assertThat(myTodoService.list(member, 0, 1).totalCount()).isEqualTo(2);
        peerEvaluationService.submit(member, roundId);
        var result = myTodoService.list(member, 0, 1);
        assertThat(result.totalCount()).isEqualTo(1);
        assertThat(result.items()).singleElement().satisfies(item -> assertThat(item.id()).isEqualTo(taskId));
    }

    @Test
    @DisplayName("업무·평가가 동시에 포함되거나 제외되는 경합에서도 개수와 목록은 같은 스냅샷이다")
    void countsAndListsOneSnapshotDuringConcurrentCompletion() throws Exception {
        long taskId = task(fixture, "동시 완료", now().plusDays(4));
        long roundId = openMid();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var writer = executor.submit(() -> {
                try { start.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException exception) { throw new RuntimeException(exception); }
                for (int iteration = 0; iteration < 100; iteration++) {
                    boolean completed = iteration % 2 == 0;
                    new TransactionTemplate(platformTransactionManager).executeWithoutResult(status -> {
                        jdbcTemplate.update("UPDATE tasks SET status=?,completed_at=? WHERE id=?",
                                completed ? "DONE" : "REVISING", completed ? now() : null, taskId);
                        jdbcTemplate.update("UPDATE evaluation_round_participants SET submitted_at=? WHERE round_id=? AND user_id=?",
                                completed ? now() : null, roundId, member);
                    });
                }
            });
            start.countDown();
            for (int read = 0; read < 100; read++) {
                var page = myTodoService.list(member, 0, 20);
                assertThat(page.totalCount()).isIn(0L, 2L);
                assertThat(page.items()).hasSize((int) page.totalCount());
            }
            writer.get(15, TimeUnit.SECONDS);
        }
    }

    private Fixture fixture(String name) {
        long spaceId = spaceService.createSpace(manager, name, null, now().minusDays(1), now().plusDays(30)).getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, now().minusDays(1), now().plusDays(1), 0L);
        for (UUID user : List.of(leader, member, colleague, outsider)) {
            spaceMembershipRepository.save(new SpaceMembership(spaceId, user, SpaceMemberRole.USER));
        }
        long teamId = teamService.createTeam(leader, spaceId, name + " 팀").id();
        for (UUID user : List.of(member, colleague)) {
            teamMembershipRepository.save(new TeamMembership(teamId, spaceId, user, TeamMembershipStatus.APPROVED, now()));
        }
        return new Fixture(spaceId, teamId);
    }

    private long openMid() {
        when(clock.instant()).thenReturn(NOW.plusSeconds(2 * 86400));
        long id = evaluationRoundService.create(manager, fixture.spaceId(), new CreateEvaluationRoundRequest(
                EvaluationRoundType.MID, now().minusSeconds(1), now().plusHours(2))).id();
        processSchedulesAndGetRound(manager, id);
        return id;
    }

    private long seedRound(Fixture target, long id, String type, String status, LocalDateTime closesAt) {
        jdbcTemplate.update("INSERT INTO evaluation_rounds(id,space_id,type,status,opens_at,closes_at) VALUES(?,?,?,?,?,?)",
                id, target.spaceId(), type, status, now().minusDays(2), closesAt);
        jdbcTemplate.update("INSERT INTO evaluation_round_participants(round_id,user_id,team_id) VALUES(?,?,?)", id, member, target.teamId());
        return id;
    }

    private long task(Fixture target, String title, LocalDateTime dueAt) {
        return taskCommandService.createTask(leader, target.teamId(), new CreateTaskRequest(title, "설명", 30,
                dueAt.minusDays(1), dueAt, List.of(new TaskAssigneeRequest(member, 100)))).id();
    }

    private UUID user(String name) {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", name)).id();
    }

    private long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private LocalDateTime now() { return LocalDateTime.now(clock); }

    private RequestPostProcessor as(UUID userId) {
        return authentication(new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of()));
    }

    private record Fixture(long spaceId, long teamId) { }
}
