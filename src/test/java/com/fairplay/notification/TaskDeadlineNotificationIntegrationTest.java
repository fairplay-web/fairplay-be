package com.fairplay.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class TaskDeadlineNotificationIntegrationTest extends PostgresIntegrationTest {
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final LocalDate DAY = LocalDate.of(2026, 11, 23);
    private static final Set<NotificationType> DEADLINE_TYPES = Set.of(
            NotificationType.TASK_DEADLINE_IN_THREE_DAYS,
            NotificationType.TASK_DEADLINE_TOMORROW, NotificationType.TASK_DUE_TODAY);

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired NotificationService notificationService;
    @Autowired NotificationWorker notificationWorker;
    @Autowired TaskDeadlineNotificationService taskDeadlineNotificationService;
    @Autowired NotificationOutboxDeliveryService notificationOutboxDeliveryService;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @MockitoBean Clock clock;
    private UUID manager, leader, member, colleague;
    private long spaceId, teamId;

    @BeforeEach
    void setUp() {
        at(DAY.atStartOfDay());
        manager = user("관리자");
        leader = user("리더");
        member = user("담당자");
        colleague = user("공동 담당자");
        spaceId = spaceService.createSpace(manager, "마감 알림 공간", null,
                DAY.minusDays(7).atStartOfDay(), DAY.plusDays(30).atStartOfDay()).getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, DAY.minusDays(7).atStartOfDay(),
                DAY.plusDays(14).atStartOfDay(), 0L);
        for (UUID userId : List.of(leader, member, colleague)) {
            spaceMembershipRepository.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER));
        }
        teamId = teamService.createTeam(leader, spaceId, "마감 알림 팀").id();
        for (UUID userId : List.of(member, colleague)) {
            teamMembershipRepository.save(new TeamMembership(teamId, spaceId, userId,
                    TeamMembershipStatus.APPROVED, DAY.atStartOfDay()));
        }
    }

    @ParameterizedTest
    @CsvSource({
        "3,TASK_DEADLINE_IN_THREE_DAYS,담당 작업의 마감이 3일 남았습니다",
        "1,TASK_DEADLINE_TOMORROW,담당 작업의 마감이 내일입니다",
        "0,TASK_DUE_TODAY,담당 작업의 마감이 오늘입니다"
    })
    @DisplayName("한국 자정부터 달력 기준 3일 전·1일 전·당일 알림을 한 번 전달한다")
    void deliversAtKoreanMidnight(int daysBefore, NotificationType expectedType, String expectedTitle) throws Exception {
        // given
        var task = task("자정 확인", DAY.plusDays(daysBefore).atTime(18, 25), Map.of(member, 100));
        long activityCount = jdbcTemplate.queryForObject("SELECT count(*) FROM activity_logs", Long.class);
        at(DAY.atStartOfDay().minusSeconds(1));
        scanAndDeliver();
        assertThat(reminders(member)).noneMatch(item -> item.type() == expectedType);

        // when
        at(DAY.atStartOfDay());
        scanAndDeliver();
        scanAndDeliver();

        // then
        var notification = reminders(member).stream().filter(item -> item.type() == expectedType).findFirst().orElseThrow();
        assertThat(reminders(member).stream().filter(item -> item.type() == expectedType)).hasSize(1);
        assertThat(notification.title()).isEqualTo(expectedTitle);
        assertThat(notification.message()).isEqualTo(task.title());
        assertThat(notification.target()).isEqualTo(new NotificationResponse.Target("TASK", task.id(), null));
        assertThat(notification.createdAt()).isEqualTo(DAY.atStartOfDay());
        assertThat(taskQueryService.getTask(member, task.id()).task().version()).isEqualTo(task.version());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM activity_logs", Long.class)).isEqualTo(activityCount);
        mockMvc.perform(get("/api/me/notifications").with(as(member)).param("size", "100"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[?(@.type == '" + expectedType + "')].title").value(contains(expectedTitle)));
    }

    @Test
    @DisplayName("당일 복구는 현재 날짜 단계만 보충하고 이틀 전·지난 마감에는 알리지 않는다")
    void recoversOnlyTodaysStages() {
        // given
        for (int days : List.of(-1, 0, 1, 2, 3, 4)) {
            task("날짜 " + days, DAY.plusDays(days).atStartOfDay(), Map.of(member, 100));
        }
        at(DAY.atTime(23, 59, 59));

        // when
        scanAndDeliver();

        // then
        assertThat(reminders(member)).extracting(NotificationResponse::type).containsExactlyInAnyOrderElementsOf(DEADLINE_TYPES);
        assertThat(reminders(member)).extracting(NotificationResponse::message)
                .containsExactlyInAnyOrder("날짜 0", "날짜 1", "날짜 3");
    }

    @Test
    @DisplayName("미완료 세 상태와 본인 생성·공동 담당자만 포함하고 완료·비소속·비담당자는 제외한다")
    void includesOnlyCurrentUnfinishedAssignees() {
        // given
        var todo = task("공동 할 일", DAY.plusDays(3).atTime(12, 0), Map.of(member, 50, colleague, 50));
        var progress = task("진행 중", DAY.plusDays(3).atTime(12, 0), Map.of(member, 100));
        taskCommandService.updateTask(member, progress.id(), update(Map.of("expectedVersion", progress.version(), "status", "IN_PROGRESS")));
        var revising = task("수정 중", DAY.plusDays(3).atTime(12, 0), Map.of(member, 100));
        complete(revising.id());
        var done = taskQueryService.getTask(member, revising.id()).task();
        taskCommandService.updateTask(member, revising.id(), update(Map.of("expectedVersion", done.version(), "status", "REVISING")));
        var completed = task("완료", DAY.plusDays(3).atTime(12, 0), Map.of(member, 100));
        complete(completed.id());
        task("리더 본인 생성", DAY.plusDays(3).atTime(12, 0), Map.of(leader, 100));
        UUID pendingUser = user("대기 중");
        spaceMembershipRepository.save(new SpaceMembership(spaceId, pendingUser, SpaceMemberRole.USER));
        teamMembershipRepository.save(new TeamMembership(teamId, spaceId, pendingUser, TeamMembershipStatus.PENDING, DAY.atStartOfDay()));
        jdbcTemplate.update("INSERT INTO task_assignments(task_id,user_id,allocation_percent) VALUES(?,?,1)", todo.id(), pendingUser);

        // when
        scanAndDeliver();

        // then
        assertThat(reminders(member)).extracting(NotificationResponse::message).containsExactlyInAnyOrder("공동 할 일", "진행 중", "수정 중");
        assertThat(reminders(colleague)).extracting(NotificationResponse::message).containsExactly("공동 할 일");
        assertThat(reminders(leader)).extracting(NotificationResponse::message).containsExactly("리더 본인 생성");
        assertThat(reminders(manager)).isEmpty();
        assertThat(reminders(pendingUser)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"complete", "deadline", "assignment", "team", "space", "delete", "date"})
    @DisplayName("예약 뒤 완료·일정·담당·소속·삭제·날짜가 바뀌면 미전달 알림을 취소한다")
    void cancelsInvalidatedReservations(String change) {
        // given
        var task = task("예약 후 변경", DAY.plusDays(3).atTime(18, 0), Map.of(member, 100));
        notificationWorker.enqueueTaskDeadlineReminders();

        // when
        switch (change) {
            case "complete" -> complete(task.id());
            case "deadline" -> taskCommandService.updateTask(leader, task.id(), update(Map.of(
                    "expectedVersion", task.version(), "dueAt", task.dueAt().plusHours(1))));
            case "assignment" -> taskCommandService.updateTask(leader, task.id(), update(Map.of(
                    "expectedVersion", task.version(), "assignees", List.of(Map.of("userId", colleague, "allocationPercent", 100)))));
            case "team" -> jdbcTemplate.update("UPDATE team_memberships SET status='REJECTED' WHERE team_id=? AND user_id=?", teamId, member);
            case "space" -> jdbcTemplate.update("DELETE FROM space_memberships WHERE space_id=? AND user_id=?", spaceId, member);
            case "delete" -> taskCommandService.deleteTask(leader, task.id(), task.version());
            case "date" -> at(DAY.plusDays(1).atStartOfDay());
            default -> throw new AssertionError(change);
        }
        notificationWorker.deliverPending();

        // then
        assertThat(reminders(member)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type='TASK_DEADLINE_IN_THREE_DAYS' AND state='PENDING'", Long.class)).isZero();
    }

    @Test
    @DisplayName("일정 변경과 새 담당자는 최신 조합만 알리고 일반 수정·읽음·재편입에는 반복하지 않는다")
    void deduplicatesEachDeadlineAndRecipient() {
        // given
        var task = task("일정 갱신", DAY.plusDays(3).atTime(18, 0), Map.of(member, 100));
        scanAndDeliver();
        notificationService.read(member, reminders(member).getFirst().id());
        var changed = taskCommandService.updateTask(leader, task.id(), update(Map.of("expectedVersion", task.version(), "title", "제목만 갱신")));
        scanAndDeliver();
        assertThat(reminders(member)).hasSize(1);

        // when
        changed = taskCommandService.updateTask(leader, task.id(), update(Map.of("expectedVersion", changed.version(), "dueAt", task.dueAt().plusHours(1),
                "assignees", List.of(Map.of("userId", member, "allocationPercent", 50), Map.of("userId", colleague, "allocationPercent", 50)))));
        scanAndDeliver();
        changed = taskCommandService.updateTask(leader, task.id(), update(Map.of("expectedVersion", changed.version(), "assignees",
                List.of(Map.of("userId", colleague, "allocationPercent", 100)))));
        taskCommandService.updateTask(leader, task.id(), update(Map.of("expectedVersion", changed.version(), "assignees",
                List.of(Map.of("userId", member, "allocationPercent", 50), Map.of("userId", colleague, "allocationPercent", 50)))));
        scanAndDeliver();

        // then
        assertThat(reminders(member)).hasSize(2);
        assertThat(reminders(colleague)).hasSize(1);
        assertThat(reminders(member)).allMatch(NotificationResponse::accessible);
    }

    @Test
    @DisplayName("같은 날 늦게 배정된 작업도 알리고 완료 후 같은 마감으로 다시 열어도 반복하지 않는다")
    void notifiesLateAssignmentsWithoutRepeatingRevisions() {
        // given
        at(DAY.atTime(17, 0));
        var task = task("늦은 배정", DAY.atTime(18, 0), Map.of(member, 100));
        scanAndDeliver();
        complete(task.id());
        var completed = taskQueryService.getTask(member, task.id()).task();

        // when
        taskCommandService.updateTask(member, task.id(), update(Map.of("expectedVersion", completed.version(), "status", "REVISING")));
        scanAndDeliver();

        // then
        assertThat(reminders(member)).hasSize(1);
    }

    @Test
    @DisplayName("세 단계를 날짜별로 한 번 전달하고 마감 다음 날에는 별도 지연 알림이 없다")
    void deliversThreeStagesWithoutOverdueAlerts() {
        // given
        task("세 단계", DAY.plusDays(3).atTime(1, 0), Map.of(member, 100));

        // when
        for (int days : List.of(0, 1, 2, 3, 4)) {
            at(DAY.plusDays(days).atStartOfDay());
            scanAndDeliver();
            scanAndDeliver();
        }

        // then
        assertThat(reminders(member)).extracting(NotificationResponse::type).containsExactly(
                NotificationType.TASK_DUE_TODAY, NotificationType.TASK_DEADLINE_TOMORROW,
                NotificationType.TASK_DEADLINE_IN_THREE_DAYS);
    }

    @Test
    @DisplayName("알림 조회·카운트·읽음은 기존 계약을 따르고 원본 삭제 후 제목과 이동 대상을 가린다")
    void integratesWithInboxAndAccessMasking() throws Exception {
        // given
        var task = task("원본 제목", DAY.atTime(18, 0), Map.of(leader, 100));
        scanAndDeliver();
        var reminder = reminders(leader).getFirst();

        // when / then
        mockMvc.perform(get("/api/me/notifications/unread-count").with(as(leader)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(1));
        mockMvc.perform(patch("/api/me/notifications/" + reminder.id() + "/read").with(as(leader)).with(csrf()))
                .andExpect(status().isNoContent());
        assertThat(notificationService.unreadCount(leader)).isZero();
        assertThat(reminders(leader).getFirst().readAt()).isNotNull();
        taskCommandService.deleteTask(leader, task.id(), task.version());
        var masked = notificationService.list(leader, NotificationFilter.ALL, false, 100, null).items().getFirst();
        assertThat(masked.accessible()).isFalse();
        assertThat(masked.type()).isNull();
        assertThat(masked.message()).isNull();
        assertThat(masked.target()).isNull();
        assertThat(notificationService.list(leader, NotificationFilter.UNREAD, true, 100, null).items()).isEmpty();
    }

    @Test
    @DisplayName("동시에 예약·전달하는 워커가 있어도 공동 담당자마다 단계별 한 건만 저장한다")
    void handlesConcurrentWorkers() throws Exception {
        // given
        task("동시 워커", DAY.plusDays(3).atTime(18, 0), Map.of(member, 50, colleague, 50));
        var candidate = taskDeadlineNotificationService.candidates().getFirst();
        CountDownLatch start = new CountDownLatch(1);

        // when
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { await(start); taskDeadlineNotificationService.enqueue(candidate); });
            var second = executor.submit(() -> { await(start); taskDeadlineNotificationService.enqueue(candidate); });
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            for (var delivery : notificationOutboxDeliveryService.pending()) {
                var firstDelivery = executor.submit(() -> notificationOutboxDeliveryService.deliver(delivery));
                var secondDelivery = executor.submit(() -> notificationOutboxDeliveryService.deliver(delivery));
                firstDelivery.get(10, TimeUnit.SECONDS);
                secondDelivery.get(10, TimeUnit.SECONDS);
            }
        }

        // then
        assertThat(reminders(member)).hasSize(1);
        assertThat(reminders(colleague)).hasSize(1);
    }

    @Test
    @DisplayName("예약과 전달의 롤백은 재처리할 수 있고 저장 장애 재시도에도 중복이 없다")
    void retriesAfterRollbacksAndStorageFailures() {
        // given
        task("재시도", DAY.plusDays(3).atTime(18, 0), Map.of(member, 100));
        new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
            taskDeadlineNotificationService.enqueue(taskDeadlineNotificationService.candidates().getFirst());
            transaction.setRollbackOnly();
        });
        notificationWorker.deliverPending();
        assertThat(reminders(member)).isEmpty();
        notificationWorker.enqueueTaskDeadlineReminders();
        var delivery = notificationOutboxDeliveryService.pending().stream()
                .filter(candidate -> DEADLINE_TYPES.contains(candidate.type())).findFirst().orElseThrow();
        new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
            notificationOutboxDeliveryService.deliver(delivery);
            transaction.setRollbackOnly();
        });
        assertThat(reminders(member)).isEmpty();

        // when
        jdbcTemplate.execute("CREATE FUNCTION reject_deadline_notification_267() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'delivery unavailable'; END $$");
        jdbcTemplate.execute("CREATE TRIGGER reject_deadline_notification_267 BEFORE INSERT ON personal_notifications FOR EACH ROW EXECUTE FUNCTION reject_deadline_notification_267()");
        try {
            notificationWorker.deliverPending();
        } finally {
            jdbcTemplate.execute("DROP TRIGGER reject_deadline_notification_267 ON personal_notifications");
            jdbcTemplate.execute("DROP FUNCTION reject_deadline_notification_267()");
        }
        assertThat(reminders(member)).isEmpty();
        at(DAY.atStartOfDay().plusSeconds(30));
        scanAndDeliver();
        scanAndDeliver();

        // then
        assertThat(reminders(member)).hasSize(1);
    }

    @Test
    @DisplayName("작업 완료가 먼저 잠금을 얻어 커밋되면 대기하던 전달은 알림을 만들지 않는다")
    void serializesDeliveryWithCompletion() throws Exception {
        // given
        var task = task("완료 경합", DAY.plusDays(3).atTime(18, 0), Map.of(member, 100));
        notificationWorker.enqueueTaskDeadlineReminders();
        var delivery = notificationOutboxDeliveryService.pending().stream()
                .filter(candidate -> DEADLINE_TYPES.contains(candidate.type())).findFirst().orElseThrow();
        CountDownLatch completed = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        CountDownLatch delivering = new CountDownLatch(1);

        // when
        try (var executor = Executors.newFixedThreadPool(2)) {
            var completion = executor.submit(() -> new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                complete(task.id());
                completed.countDown();
                await(commit);
            }));
            await(completed);
            var notification = executor.submit(() -> {
                delivering.countDown();
                notificationOutboxDeliveryService.deliver(delivery);
            });
            try {
                await(delivering);
                assertThat(notification.isDone()).isFalse();
            } finally {
                commit.countDown();
            }
            completion.get(10, TimeUnit.SECONDS);
            notification.get(10, TimeUnit.SECONDS);
        }

        // then
        assertThat(reminders(member)).isEmpty();
        assertThat(taskQueryService.getTask(member, task.id()).task().status().name()).isEqualTo("DONE");
    }

    @Test
    @DisplayName("여러 스페이스의 본인 담당 작업을 각각 알리고 다른 공간 관리자에게는 보내지 않는다")
    void coversAllCurrentSpaces() {
        // given
        task("첫 공간", DAY.plusDays(1).atTime(18, 0), Map.of(member, 100));
        long secondSpaceId = spaceService.createSpace(manager, "두 번째 공간", null,
                DAY.minusDays(1).atStartOfDay(), DAY.plusDays(30).atStartOfDay()).getId();
        spaceService.updateTeamBuildingPeriod(manager, secondSpaceId, DAY.minusDays(1).atStartOfDay(), DAY.plusDays(5).atStartOfDay(), 0L);
        for (UUID userId : List.of(leader, member)) {
            spaceMembershipRepository.save(new SpaceMembership(secondSpaceId, userId, SpaceMemberRole.USER));
        }
        long secondTeamId = teamService.createTeam(leader, secondSpaceId, "두 번째 팀").id();
        teamMembershipRepository.save(new TeamMembership(secondTeamId, secondSpaceId, member, TeamMembershipStatus.APPROVED, DAY.atStartOfDay()));
        taskCommandService.createTask(leader, secondTeamId, new CreateTaskRequest("두 번째 공간 작업", "다른 공간", 60,
                DAY.atStartOfDay(), DAY.plusDays(1).atTime(8, 0), List.of(new TaskAssigneeRequest(member, 100))));

        // when
        scanAndDeliver();

        // then
        assertThat(reminders(member)).extracting(NotificationResponse::spaceId).containsExactlyInAnyOrder(spaceId, secondSpaceId);
        assertThat(reminders(manager)).isEmpty();
    }

    @Test
    @DisplayName("작업 하나의 예약 장애는 다른 작업 알림을 막지 않고 다음 실행에서 복구한다")
    void recoversReservationFailureIndependently() {
        // given
        var failedTask = task("예약 재시도", DAY.atTime(18, 0), Map.of(member, 100));
        task("정상 예약", DAY.atTime(18, 0), Map.of(member, 100));
        jdbcTemplate.execute("CREATE FUNCTION reject_deadline_reservation_267() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                + "IF NEW.type='TASK_DUE_TODAY' AND NEW.task_id=" + failedTask.id()
                + " THEN RAISE EXCEPTION 'reservation unavailable'; END IF; RETURN NEW; END $$");
        jdbcTemplate.execute("CREATE TRIGGER reject_deadline_reservation_267 BEFORE INSERT ON personal_notification_outbox "
                + "FOR EACH ROW EXECUTE FUNCTION reject_deadline_reservation_267()");

        // when
        try {
            scanAndDeliver();
        } finally {
            jdbcTemplate.execute("DROP TRIGGER reject_deadline_reservation_267 ON personal_notification_outbox");
            jdbcTemplate.execute("DROP FUNCTION reject_deadline_reservation_267()");
        }
        assertThat(reminders(member)).extracting(NotificationResponse::message).containsExactly("정상 예약");
        scanAndDeliver();

        // then
        assertThat(reminders(member)).extracting(NotificationResponse::message).containsExactlyInAnyOrder("예약 재시도", "정상 예약");
    }

    private void complete(long taskId) {
        var task = taskQueryService.getTask(member, taskId).task();
        if (task.status().name().equals("TODO")) {
            task = taskCommandService.updateTask(member, taskId, update(Map.of("expectedVersion", task.version(), "status", "IN_PROGRESS")));
        }
        var contribution = jsonMapper.convertValue(Map.of("expectedVersion", task.version(),
                "contributionDescription", "담당한 범위의 구현과 확인을 마쳤습니다."), UpdateTaskContributionRequest.class);
        taskCommandService.updateContribution(member, taskId, contribution);
        deliverableCommandService.createTextDeliverable(member, teamId, new CreateDeliverableRequest(taskId, "완료 근거", null, "검증한 결과입니다."));
        var current = taskQueryService.getTask(member, taskId).task();
        taskCommandService.updateTask(member, taskId, update(Map.of("expectedVersion", current.version(), "status", "DONE")));
    }

    private TaskResponse task(String title, LocalDateTime dueAt, Map<UUID, Integer> assignments) {
        return taskCommandService.createTask(leader, teamId, new CreateTaskRequest(title, "마감 계약 검증", 90,
                dueAt.minusDays(7), dueAt, assignments.entrySet().stream()
                        .map(entry -> new TaskAssigneeRequest(entry.getKey(), entry.getValue())).toList()));
    }

    private UUID user(String name) {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", name)).id();
    }

    private void at(LocalDateTime time) {
        when(clock.instant()).thenReturn(time.toInstant(KST));
        when(clock.getZone()).thenReturn(KST);
    }

    private UpdateTaskRequest update(Map<String, Object> fields) {
        return jsonMapper.convertValue(fields, UpdateTaskRequest.class);
    }

    private void scanAndDeliver() {
        notificationWorker.enqueueTaskDeadlineReminders();
        notificationWorker.deliverPending();
    }

    private List<NotificationResponse> reminders(UUID userId) {
        return notificationService.list(userId, NotificationFilter.ALL, false, 100, null).items().stream()
                .filter(item -> item.type() != null && DEADLINE_TYPES.contains(item.type())).toList();
    }

    private RequestPostProcessor as(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId.toString(), null, List.of()));
    }

    private void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("경합 검증 시간 초과");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }
}
