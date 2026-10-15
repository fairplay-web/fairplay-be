package com.fairplay.task;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.service.DeliverableService;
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
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskService;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.nullValue;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TaskContractIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-03T12:00:00Z");
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired TeamMembershipRepository teamMembers;
    @Autowired TaskService tasks;
    @Autowired DeliverableService deliverables;
    @Autowired TaskRepository taskRepository;
    @Autowired SpaceRepository spaceRepository;
    @Autowired TeamRepository teamRepository;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean Clock clock;

    @BeforeEach
    void setTime() {
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(NOW);
    }

    @Test
    @DisplayName("계획 시작일을 UTC로 생성·조회하며 미래 시작일이어도 담당자는 작업을 진행한다")
    void createsAndReadsPlannedScheduleWithoutBlockingWork() throws Exception {
        Fixture fixture = fixture();
        var response = createScheduled(fixture, "\"startAt\":\"2026-10-10T18:00:00+09:00\",", "2026-10-12T00:00:00Z")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.startAt").value("2026-10-10T09:00:00Z"))
                .andReturn().getResponse().getContentAsString();
        long taskId = mapper.readTree(response).get("id").asLong();
        mvc.perform(get("/api/teams/" + fixture.team().id() + "/tasks").with(as(fixture.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].startAt").value("2026-10-10T09:00:00Z"));
        mvc.perform(get("/api/tasks/" + taskId).with(as(fixture.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.task.startAt").value("2026-10-10T09:00:00Z"));
        mvc.perform(get("/api/teams/" + fixture.team().id() + "/members/" + fixture.member() + "/contributions")
                        .with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].startAt").value("2026-10-10T09:00:00Z"));
        change(fixture.member(), taskId, "{\"expectedVersion\":0,\"status\":\"IN_PROGRESS\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
    }

    @Test
    @DisplayName("생성은 계획 시작일 필수이며 오프셋 누락·잘못된 시각·마감 이후 시작을 저장하지 않는다")
    void rejectsInvalidCreationSchedule() throws Exception {
        Fixture fixture = fixture();
        for (String start : List.of("", "\"startAt\":null,", "\"startAt\":\"2026-10-10T00:00:00\",",
                "\"startAt\":\"invalid\",", "\"startAt\":\"2026-10-11T00:00:00Z\",")) {
            createScheduled(fixture, start, "2026-10-10T00:00:00Z")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(tasks.getTasks(fixture.member(), fixture.team().id())).isEmpty();
        createScheduled(fixture, "\"startAt\":\"2026-01-01T09:00:00+09:00\",", "2026-01-01T00:00:00Z")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.startAt").value("2026-01-01T00:00:00Z"));
    }

    @Test
    @DisplayName("일정 수정은 저장된 반대쪽 날짜와 비교하며 실패 시 버전·내용·감사 기록을 보존한다")
    void validatesMergedScheduleAtomically() throws Exception {
        Fixture fixture = fixture();
        TaskResponse task = create(fixture, fixture.member());
        long logs = taskLogCount(task.id());
        TaskResponse before = tasks.getTask(fixture.member(), task.id()).task();
        for (String fields : List.of("\"startAt\":\"2026-01-02T00:00:00Z\"", "\"dueAt\":\"2025-12-30T00:00:00Z\"")) {
            change(fixture.member(), task.id(), "{\"expectedVersion\":0,\"title\":\"저장하지 않을 제목\"," + fields + "}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            assertThat(tasks.getTask(fixture.member(), task.id()).task()).isEqualTo(before);
            assertThat(taskLogCount(task.id())).isEqualTo(logs);
        }
        change(fixture.member(), task.id(), """
                {"expectedVersion":0,"startAt":"2026-01-02T00:00:00Z","dueAt":"2026-01-02T09:00:00+09:00"}
                """).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.startAt").value("2026-01-02T00:00:00Z"));
        change(fixture.member(), task.id(), "{\"expectedVersion\":1,\"title\":\"일정 유지\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.startAt").value("2026-01-02T00:00:00Z"));
    }

    @Test
    @DisplayName("계획 시작일 수정은 담당자·리더·부리더만 허용하고 버전과 승인 상태 잠금을 따른다")
    void appliesPermissionsVersionsAndStateLocksToStartAt() throws Exception {
        Fixture fixture = fixture();
        TaskResponse task = create(fixture, fixture.member());
        String fields = ",\"startAt\":\"2025-12-30T00:00:00Z\"}";
        for (UUID actor : List.of(fixture.reviewer(), fixture.manager())) {
            change(actor, task.id(), "{\"expectedVersion\":0" + fields)
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        long version = 0;
        for (UUID actor : List.of(fixture.member(), fixture.leader(), fixture.deputy())) {
            change(actor, task.id(), "{\"expectedVersion\":" + version + fields).andExpect(status().isOk());
            version++;
        }
        change(fixture.member(), task.id(), "{\"expectedVersion\":0" + fields)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        for (String state : List.of("PENDING_APPROVAL", "DONE")) {
            jdbc.update("UPDATE tasks SET status=? WHERE id=?", state, task.id());
            change(fixture.member(), task.id(), "{\"expectedVersion\":" + version + fields)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_LOCKED"));
        }
    }

    @Test
    @DisplayName("계획 시작일 미설정 작업은 null로 조회하고 다른 수정으로 채우지 않으며 직접 지정할 수 있다")
    void preservesUnspecifiedPlannedStartUntilExplicitlySet() throws Exception {
        Fixture fixture = fixture();
        TaskResponse task = create(fixture, fixture.member());
        jdbc.update("UPDATE tasks SET start_at=NULL WHERE id=?", task.id());
        assertThat(tasks.getTask(fixture.member(), task.id()).task().startAt()).isNull();
        change(fixture.member(), task.id(), "{\"expectedVersion\":0,\"title\":\"일정 미설정 유지\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.startAt").value(nullValue()));
        mvc.perform(get("/api/teams/" + fixture.team().id() + "/members/" + fixture.member() + "/contributions")
                        .with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].startAt").value(nullValue()));
        change(fixture.member(), task.id(), "{\"expectedVersion\":1,\"startAt\":\"2025-12-31T00:00:00Z\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.startAt").value("2025-12-31T00:00:00Z"));
    }

    private ResultActions createScheduled(Fixture fixture, String startField, String dueAt) throws Exception {
        return mvc.perform(post("/api/teams/" + fixture.team().id() + "/tasks").with(as(fixture.member())).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"title":"계획 작업","description":"작업의 수행 내용을 정리합니다.","weight":3,
                         %s "dueAt":"%s","assignees":[{"userId":"%s","allocationPercent":100}],"completionReviewerId":"%s"}
                        """.formatted(startField, dueAt, fixture.member(), fixture.leader())));
    }

    @Test
    @DisplayName("리더·부리더·현재 담당자는 상세를 수정하고 현재 담당자만 상태를 변경한다")
    void separatesDetailsAndStatusPermissions() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        change(f.reviewer(), task.id(), "{\"expectedVersion\":0,\"title\":\"비담당 팀원 수정\"}")
                .andExpect(status().isForbidden());
        change(f.member(), task.id(), "{\"expectedVersion\":0,\"title\":\"담당자 수정\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        change(f.leader(), task.id(), "{\"expectedVersion\":1,\"status\":\"IN_PROGRESS\"}")
                .andExpect(status().isForbidden());
        change(f.member(), task.id(), "{\"expectedVersion\":1,\"status\":\"IN_PROGRESS\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
        change(f.deputy(), task.id(), "{\"expectedVersion\":2,\"title\":\"부리더 수정\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(3));
        change(f.leader(), task.id(), "{\"expectedVersion\":3,\"weight\":8}")
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("일반 담당자는 모든 작업 필드·상태·배분을 수정하고 자신을 제외하면 이후 수정 권한을 잃는다")
    void assigneeEditsAllFieldsAndLosesAccessAfterSelfRemoval() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        change(f.member(), task.id(), """
                {"expectedVersion":0,"title":"담당자 수정","description":"범위 변경","weight":5,
                 "startAt":"2026-09-01T00:00:00Z","dueAt":"2026-10-20T18:00:00+09:00","status":"IN_PROGRESS",
                 "assignees":[{"userId":"%s","allocationPercent":100}]}
                """.formatted(f.reviewer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("담당자 수정"))
                .andExpect(jsonPath("$.description").value("범위 변경"))
                .andExpect(jsonPath("$.weight").value(5))
                .andExpect(jsonPath("$.dueAt").value("2026-10-20T09:00:00Z"))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignees[0].userId").value(f.reviewer().toString()))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.lastActivityAt").value("2026-10-03T12:01:00Z"))
                .andExpect(jsonPath("$.completionBlockReason").value("NOT_ASSIGNEE"));
        for (String field : List.of("\"title\":\"재수정\"", "\"status\":\"TODO\"",
                "\"assignees\":[{\"userId\":\"" + f.member() + "\",\"allocationPercent\":100}]")) {
            change(f.member(), task.id(), "{\"expectedVersion\":1," + field + "}")
                    .andExpect(status().isForbidden());
        }
        String audit = jdbc.queryForObject("SELECT after_json::text FROM activity_logs WHERE action='TASK_UPDATED' AND target_id=? ORDER BY id DESC LIMIT 1",
                String.class, task.id());
        assertThat(audit).contains("title", "description", "weight", "dueAt", "assignees", "status");
        assertThat(jdbc.queryForObject("SELECT actor_id FROM activity_logs WHERE action='TASK_UPDATED' AND target_id=? ORDER BY id DESC LIMIT 1",
                UUID.class, task.id())).isEqualTo(f.member());
        change(f.reviewer(), task.id(), "{\"expectedVersion\":1,\"title\":\"새 담당자 수정\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
    }

    @Test
    @DisplayName("일반 담당자는 배분 변경으로 부적격해지는 승인자를 같은 요청에서 교체한다")
    void assigneeReassignmentRevalidatesReviewer() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.deputy(), f.member());
        tasks.updateTask(f.leader(), task.id(), new UpdateTaskRequest(0L, null, null, null, null, null, null, null, f.reviewer()));
        TaskResponse changed = tasks.updateTask(f.member(), task.id(), new UpdateTaskRequest(1L, null, null, null, null, null,
                TaskStatus.IN_PROGRESS, List.of(new TaskAssigneeRequest(f.member(), 50),
                new TaskAssigneeRequest(f.reviewer(), 50)), f.leader()));
        assertThat(changed.completionReviewerId()).isEqualTo(f.leader());
        assertThat(changed.completionBlockReason()).isNotNull();
        assertThat(changed.completionBlockReason()).isEqualTo(CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED);
        assertThat(changed.version()).isEqualTo(2);
        assertThat(taskLogCount(task.id())).isEqualTo(2);
    }

    @Test
    @DisplayName("혼합 요청은 변경 전 담당자를 기준으로 권한을 검사하여 자신을 배정하는 우회를 막는다")
    void checksOriginalAssignmentsForMixedRequest() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        change(f.leader(), task.id(), """
                {"expectedVersion":0,"status":"IN_PROGRESS","assignees":[{"userId":"%s","allocationPercent":100}]}
                """.formatted(f.leader())).andExpect(status().isForbidden());
        assertThat(tasks.getTask(f.leader(), task.id()).task()).isEqualTo(task);
        assertThat(taskLogCount(task.id())).isZero();
    }

    @Test
    @DisplayName("MANAGER·미승인 신청자·외부인은 보드·상세·수정·삭제·승인자 지정 권한이 없다")
    void managerDoesNotInheritTaskAccess() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        for (UUID actor : List.of(f.manager(), f.pending(), f.outsider())) {
            mvc.perform(get("/api/teams/" + f.team().id() + "/tasks").with(as(actor)))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/api/tasks/" + task.id()).with(as(actor))).andExpect(status().isForbidden());
            change(actor, task.id(), "{\"expectedVersion\":0,\"title\":\"변경\"}")
                    .andExpect(status().isForbidden());
            remove(actor, task.id(), "0").andExpect(status().isForbidden());
            reviewer(actor, task.id(), f.reviewer(), 0).andExpect(status().isForbidden());
        }
        assertThat(tasks.getTask(f.leader(), task.id()).task()).isEqualTo(task);
    }

    @Test
    @DisplayName("수정 필드 생략은 보존하고 명시적 null은 모든 필드에서 거절한다")
    void rejectsExplicitNullButAllowsOmission() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader());
        for (String field : List.of("title", "description", "weight", "startAt", "dueAt", "status", "assignees", "completionReviewerId")) {
            change(f.leader(), task.id(), "{\"expectedVersion\":0,\"" + field + "\":null}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        change(f.leader(), task.id(), "{\"expectedVersion\":0,\"title\":\"이름만 변경\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.description").value(task.description()))
                .andExpect(jsonPath("$.weight").value(task.weight()))
                .andExpect(jsonPath("$.status").value("TODO"));
    }

    @Test
    @DisplayName("버전은 필수이며 음수·누락·빈 수정·잘못된 삭제 쿼리는 공통 오류로 응답한다")
    void validatesVersionAndQuery() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader());
        for (String body : List.of("{\"title\":\"변경\"}", "{\"expectedVersion\":null,\"title\":\"변경\"}",
                "{\"expectedVersion\":-1,\"title\":\"변경\"}")) {
            change(f.leader(), task.id(), body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        change(f.leader(), task.id(), "{\"expectedVersion\":0}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TASK_UPDATE_REQUIRED"));
        mvc.perform(delete("/api/tasks/" + task.id()).with(as(f.leader())).with(csrf()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        for (String version : List.of("-1", "wrong")) {
            remove(f.leader(), task.id(), version).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    @Test
    @DisplayName("직접 승인 상태 변경은 거절하고 승인 대기·완료 작업은 수정·삭제·승인자 지정에서 잠긴다")
    void locksApprovalStates() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.member());
        for (String state : List.of("PENDING_APPROVAL", "DONE")) {
            change(f.leader(), task.id(), "{\"expectedVersion\":0,\"status\":\"" + state + "\"}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TASK_STATUS"));
            jdbc.update("UPDATE tasks SET status = ? WHERE id = ?", state, task.id());
            change(f.leader(), task.id(), "{\"expectedVersion\":0,\"title\":\"수정\"}")
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_LOCKED"));
            change(f.member(), task.id(), "{\"expectedVersion\":0,\"title\":\"담당자 수정\"}")
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_LOCKED"));
            remove(f.leader(), task.id(), "0").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("TASK_LOCKED"));
            reviewer(f.leader(), task.id(), f.reviewer(), 0).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("TASK_LOCKED"));
            jdbc.update("UPDATE tasks SET status = 'TODO' WHERE id = ?", task.id());
        }
        assertThat(taskLogCount(task.id())).isZero();
    }

    @Test
    @DisplayName("오래된 버전은 수정·삭제·승인자 지정에서 충돌하며 데이터와 기록을 추가하지 않는다")
    void staleRequestsHaveNoSideEffects() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.deputy());
        change(f.leader(), task.id(), "{\"expectedVersion\":0,\"title\":\"최신\"}").andExpect(status().isOk());
        TaskResponse latest = tasks.getTask(f.leader(), task.id()).task();
        change(f.leader(), task.id(), "{\"expectedVersion\":0,\"title\":\"이전\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        remove(f.leader(), task.id(), "0").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        reviewer(f.leader(), task.id(), f.reviewer(), 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        assertThat(tasks.getTask(f.leader(), task.id()).task()).isEqualTo(latest);
        assertThat(taskLogCount(task.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("동일 버전의 동시 수정은 하나만 성공하며 담당자 배분과 감사 기록도 한 번 반영된다")
    void concurrentUpdatesOnlyOneWins() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        List<String> results = concurrently(
                () -> outcome(() -> tasks.updateTask(f.leader(), task.id(), update(0, "첫 수정", f.member()))),
                () -> outcome(() -> tasks.updateTask(f.deputy(), task.id(), update(0, "둘째 수정", f.reviewer()))));
        assertThat(results).containsExactlyInAnyOrder("OK", "VERSION_CONFLICT");
        TaskResponse latest = tasks.getTask(f.leader(), task.id()).task();
        assertThat(latest.version()).isEqualTo(1);
        assertThat(latest.assignees()).hasSize(1);
        assertThat(taskLogCount(task.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("동시 수정과 삭제는 하나만 성공하고 삭제가 먼저 끝나면 수정은 404로 종료한다")
    void updateAndDeleteAreSerialized() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        List<String> results = concurrently(
                () -> outcome(() -> tasks.updateTask(f.leader(), task.id(), update(0, "수정", f.member()))),
                () -> outcome(() -> tasks.deleteTask(f.deputy(), task.id(), 0L)));
        assertThat(results).contains("OK");
        assertThat(results.stream().filter("OK"::equals).count()).isEqualTo(1);
        assertThat(results.stream().filter(value -> !value.equals("OK")).toList())
                .allMatch(value -> value.equals("VERSION_CONFLICT") || value.equals("TASK_NOT_FOUND"));
        long rows = jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE id = ?", Long.class, task.id());
        assertThat(taskLogCount(task.id())).isEqualTo(rows);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_assignments WHERE task_id = ?", Long.class, task.id()))
                .isEqualTo(rows);
    }

    @Test
    @DisplayName("감사 기록 저장이 실패하면 작업 필드·배분·버전 변경을 모두 롤백한다")
    void auditFailureRollsBackTaskAndAssignments() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        jdbc.execute("ALTER TABLE activity_logs ADD CONSTRAINT reject_task_update CHECK (action <> 'TASK_UPDATED')");
        try {
            assertThatThrownBy(() -> tasks.updateTask(f.leader(), task.id(), new UpdateTaskRequest(0L,
                    "롤백", null, null, null, null, null, List.of(new TaskAssigneeRequest(f.reviewer(), 100)), f.deputy())))
                    .isInstanceOf(RuntimeException.class);
            assertThat(tasks.getTask(f.leader(), task.id()).task()).isEqualTo(task);
            assertThat(taskLogCount(task.id())).isZero();
        } finally {
            jdbc.execute("ALTER TABLE activity_logs DROP CONSTRAINT reject_task_update");
        }
    }

    @Test
    @DisplayName("변경한 필드만 감사 기록에 남기며 단순 조회와 같은 값 수정은 활동 시각을 바꾸지 않는다")
    void activityTimeTracksMeaningfulChanges() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        assertThat(task.lastActivityAt()).isEqualTo(task.createdAt());
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        TaskResponse noOp = tasks.updateTask(f.leader(), task.id(), new UpdateTaskRequest(0L, task.title(), null, null, null, null, null, null, null));
        assertThat(noOp.version()).isEqualTo(1);
        assertThat(noOp.lastActivityAt()).isEqualTo(task.lastActivityAt());
        assertThat(noOp.updatedAt().toInstant()).isEqualTo(NOW.plusSeconds(60));
        TaskResponse changed = tasks.updateTask(f.leader(), task.id(), new UpdateTaskRequest(1L, "새 제목", null, null, null, null, null, null, null));
        assertThat(changed.lastActivityAt().toInstant()).isEqualTo(NOW.plusSeconds(60));
        when(clock.instant()).thenReturn(NOW.plusSeconds(120));
        assertThat(tasks.getTask(f.member(), task.id()).task().lastActivityAt()).isEqualTo(changed.lastActivityAt());
        String before = jdbc.queryForObject("SELECT before_json::text FROM activity_logs WHERE action='TASK_UPDATED'"
                + " AND target_id=? ORDER BY id DESC LIMIT 1", String.class, task.id());
        assertThat(before).contains("title", "version", "taskId", "teamId").doesNotContain("description", "dueAt", "assignees");
    }

    @Test
    @DisplayName("중복·미승인·다른 팀 담당자·잘못된 총배분은 기존 배분을 보존하며 거절한다")
    void invalidAssignmentsDoNotReplaceExistingAllocation() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        for (UUID invalid : List.of(f.pending(), f.outsider(), f.manager())) {
            change(f.leader(), task.id(), """
                    {"expectedVersion":0,"assignees":[{"userId":"%s","allocationPercent":100}]}
                    """.formatted(invalid)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_TASK_ASSIGNEES"));
        }
        change(f.leader(), task.id(), """
                {"expectedVersion":0,"assignees":[{"userId":"%s","allocationPercent":50},{"userId":"%s","allocationPercent":50}]}
                """.formatted(f.member(), f.member())).andExpect(status().isBadRequest());
        change(f.leader(), task.id(), """
                {"expectedVersion":0,"assignees":[{"userId":"%s","allocationPercent":70}]}
                """.formatted(f.member())).andExpect(status().isBadRequest());
        assertThat(tasks.getTask(f.leader(), task.id()).task()).isEqualTo(task);
        assertThat(taskLogCount(task.id())).isZero();
    }

    @Test
    @DisplayName("보드는 생성 시각·ID 역순으로 안정 정렬하고 상세 조회는 아직 없는 산출물·승인 정보를 빈 값으로 제공한다")
    void boardOrderAndDetailReflectCurrentDomains() throws Exception {
        Fixture f = fixture();
        TaskResponse first = create(f, f.member());
        TaskResponse second = create(f, f.leader());
        assertThat(tasks.getTasks(f.member(), f.team().id())).extracting(TaskResponse::id)
                .containsExactly(second.id(), first.id());
        mvc.perform(get("/api/tasks/" + first.id()).with(as(f.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.task.id").value(first.id()))
                .andExpect(jsonPath("$.deliverableSummary").isEmpty()).andExpect(jsonPath("$.approvalStatus").isEmpty())
                .andExpect(jsonPath("$.task.lastActivityAt").value("2026-10-03T12:00:00Z"));
        mvc.perform(get("/api/tasks/999999").with(as(f.member())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        mvc.perform(get("/api/tasks/" + first.id())).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/teams/999999/tasks").with(as(f.member())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
    }

    @Test
    @DisplayName("완료 안내는 선택한 승인자로 계산하며 비담당 승인자는 역할 변경 후에도 유지된다")
    void computesCompletionHintsAndReevaluatesDeputy() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        assertThat(task.completionBlockReason()).isEqualTo(CompletionBlockReason.NOT_ASSIGNEE);
        assertThat(tasks.getTask(f.member(), task.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.INVALID_TASK_STATE);
        tasks.updateTask(f.member(), task.id(), statusChange(0));
        assertThat(tasks.getTask(f.member(), task.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.DELIVERABLE_REQUIRED);
        deliverables.create(f.member(), f.team().id(), new CreateDeliverableRequest(task.id(), "결과", null,
                DeliverableCategory.DEVELOPMENT, "작업 설명에 따른 결과를 작성했습니다."));
        assertThat(tasks.getTask(f.member(), task.id()).task().completionBlockReason()).isNull();
        TaskResponse leadersTask = create(f, f.leader(), f.member());
        tasks.updateTask(f.member(), leadersTask.id(), statusChange(0));
        assertThat(tasks.getTask(f.member(), leadersTask.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED);
        teams.assignDeputy(f.leader(), f.team().id(), f.member());
        TaskResponse retained = tasks.getTask(f.member(), leadersTask.id()).task();
        assertThat(retained.completionBlockReason()).isEqualTo(CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED);
        assertThat(retained.completionReviewerId()).isEqualTo(f.deputy());
    }

    @Test
    @DisplayName("생성 승인자는 필수 UUID이며 승인된 비담당 팀원을 선택하면 리더로 자동 교체하지 않는다")
    void requiresExplicitReviewerOnCreation() throws Exception {
        Fixture f = fixture();
        String base = """
                {"title":"작업","description":"설명","weight":1,"startAt":"2026-09-01T00:00:00Z","dueAt":"2026-10-10T00:00:00Z",
                 "assignees":[{"userId":"%s","allocationPercent":100}]%s}
                """;
        for (String field : List.of("", ",\"completionReviewerId\":null", ",\"completionReviewerId\":\"bad\"")) {
            mvc.perform(post("/api/teams/" + f.team().id() + "/tasks").with(as(f.member())).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(base.formatted(f.member(), field)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        for (UUID invalid : List.of(f.member(), f.pending(), f.manager(), f.outsider())) {
            mvc.perform(post("/api/teams/" + f.team().id() + "/tasks").with(as(f.member())).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(base.formatted(f.member(), ",\"completionReviewerId\":\"" + invalid + "\"")))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REVIEWER"));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_assignments", Long.class)).isZero();
        mvc.perform(post("/api/teams/" + f.team().id() + "/tasks").with(as(f.member())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(base.formatted(f.member(), ",\"completionReviewerId\":\"" + f.reviewer() + "\"")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.completionReviewerId").value(f.reviewer().toString()));
    }

    @Test
    @DisplayName("전원 담당 예외로 선택된 부리더가 역할을 잃으면 자동 재배정하지 않고 적격 승인자로 교체해야 한다")
    void revalidatesAllAssignedReviewerAfterRoleChange() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.deputy(), f.member(), f.reviewer());
        tasks.updateTask(f.member(), task.id(), new UpdateTaskRequest(0L, null, null, null, null, null, null, null, f.deputy()));
        tasks.updateTask(f.member(), task.id(), statusChange(1));
        teams.assignDeputy(f.leader(), f.team().id(), f.member());
        TaskResponse invalid = tasks.getTask(f.reviewer(), task.id()).task();
        assertThat(invalid.completionReviewerId()).isEqualTo(f.deputy());
        assertThat(invalid.completionBlockReason()).isEqualTo(CompletionBlockReason.REVIEWER_UNAVAILABLE);
        assertThatThrownBy(() -> tasks.updateTask(f.member(), task.id(),
                new UpdateTaskRequest(2L, "변경", null, null, null, null, null, null, null)))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("INVALID_REVIEWER");
        tasks.updateTask(f.reviewer(), task.id(), new UpdateTaskRequest(2L, null, null, null, null, null, null, null, f.leader()));
        assertThat(tasks.getTask(f.reviewer(), task.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED);
    }

    @Test
    @DisplayName("전원 담당 이후 새 팀원이 승인되면 담당 리더 예외를 중단하고 비담당 승인자를 다시 선택한다")
    void revalidatesAllAssignedExceptionAfterNewMemberApproval() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.deputy(), f.member(), f.reviewer());
        tasks.updateTask(f.member(), task.id(), statusChange(0));
        TeamMembership pending = teamMembers.findByTeamIdAndUserId(f.team().id(), f.pending()).orElseThrow();
        teams.decideApplication(f.leader(), pending.getId(), TeamMembershipStatus.APPROVED);
        TaskResponse changedTeam = tasks.getTask(f.member(), task.id()).task();
        assertThat(changedTeam.completionReviewerId()).isEqualTo(f.leader());
        assertThat(changedTeam.completionBlockReason()).isEqualTo(CompletionBlockReason.REVIEWER_UNAVAILABLE);
        tasks.updateTask(f.member(), task.id(), new UpdateTaskRequest(1L, null, null, null, null, null, null, null, f.pending()));
        assertThat(tasks.getTask(f.member(), task.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED);
    }

    @Test
    @DisplayName("작업 승인자는 DB에서도 필수이며 미지정 상태를 저장할 수 없다")
    void requiresReviewerInDatabase() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        assertThatThrownBy(() -> jdbc.update("UPDATE tasks SET completion_reviewer_id=NULL WHERE id=?", task.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(tasks.getTask(f.member(), task.id()).task().completionReviewerId()).isEqualTo(task.completionReviewerId());
    }

    @Test
    @DisplayName("작업 생성은 승인 팀원 2명부터 허용하고 대기·거절 인원은 제외하며 실패 시 작업·배분을 저장하지 않는다")
    void requiresTwoApprovedMembersBeforeCreatingTask() {
        Fixture f = fixture();
        TeamDetailResponse solo = teams.createTeam(f.manager(), f.space().getId(), "1인 팀");
        CreateTaskRequest request = new CreateTaskRequest("작업", "설명", 1,
                (OffsetDateTime.parse("2026-01-01T00:00:00Z")).minusDays(1),
                OffsetDateTime.parse("2026-01-01T00:00:00Z"), List.of(new TaskAssigneeRequest(f.manager(), 100)), f.pending());
        assertThatThrownBy(() -> tasks.createTask(f.manager(), solo.id(), request))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("INSUFFICIENT_TEAM_MEMBERS");
        assertThat(teams.getTeamDetail(f.manager(), solo.id()).canCreateTask()).isFalse();
        TeamMembership pending = teams.apply(f.pending(), solo.id());
        UUID rejectedUser = user("rejected");
        spaceMembers.save(new SpaceMembership(f.space().getId(), rejectedUser, SpaceMemberRole.USER));
        TeamMembership rejected = teams.apply(rejectedUser, solo.id());
        teams.decideApplication(f.manager(), rejected.getId(), TeamMembershipStatus.REJECTED);
        assertThatThrownBy(() -> tasks.createTask(f.manager(), solo.id(), request))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("INSUFFICIENT_TEAM_MEMBERS");
        assertThat(teams.getTeamDetail(f.manager(), solo.id()).approvedMemberCount()).isEqualTo(1);
        assertThat(teams.getTeamDetail(f.pending(), solo.id()).canCreateTask()).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_assignments", Long.class)).isZero();

        teams.decideApplication(f.manager(), pending.getId(), TeamMembershipStatus.APPROVED);
        assertThat(teams.getTeamDetail(f.manager(), solo.id()).canCreateTask()).isTrue();
        assertThat(teams.getTeamDetail(f.pending(), solo.id()).canCreateTask()).isTrue();
        assertThat(teams.getTeamDetail(rejectedUser, solo.id()).canCreateTask()).isFalse();
        assertThat(tasks.createTask(f.manager(), solo.id(), request).id()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_assignments", Long.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("리더·부리더·현재 담당자가 승인자를 변경하고 일반 비담당 팀원은 변경할 수 없다")
    void assignsFallbackAndUnblocksCompletionHint() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.deputy());
        reviewer(f.deputy(), task.id(), f.reviewer(), 0).andExpect(status().isOk());
        reviewer(f.member(), task.id(), f.reviewer(), 0).andExpect(status().isForbidden());
        reviewer(f.leader(), task.id(), f.reviewer(), 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(task.id())).andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.completionReviewerId").value(f.reviewer().toString()));
        TaskResponse active = tasks.updateTask(f.leader(), task.id(), statusChange(2));
        assertThat(active.completionBlockReason()).isEqualTo(CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED);
        assertThat(active.completionReviewerId()).isEqualTo(f.reviewer());
        assertThat(taskLogCount(task.id())).isEqualTo(3);
    }

    @Test
    @DisplayName("비담당 팀원을 자유롭게 선택하고 전원 담당일 때만 담당 리더·부리더를 허용한다")
    void validatesFallbackAvailabilityAndCandidate() throws Exception {
        Fixture f = fixture();
        TaskResponse memberTask = create(f, f.member());
        reviewer(f.member(), memberTask.id(), f.reviewer(), 0).andExpect(status().isOk());
        assertThat(tasks.getTask(f.member(), memberTask.id()).task().completionReviewerId()).isEqualTo(f.reviewer());
        TaskResponse leadersTask = create(f, f.leader(), f.deputy());
        for (UUID invalid : List.of(f.leader(), f.deputy(), f.pending(), f.outsider(), f.manager())) {
            reviewer(f.leader(), leadersTask.id(), invalid, 0).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REVIEWER"));
        }
        TaskResponse allAssigned = create(f, f.leader(), f.deputy(), f.member(), f.reviewer());
        reviewer(f.leader(), allAssigned.id(), f.reviewer(), 0).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REVIEWER"));
        reviewer(f.member(), allAssigned.id(), f.deputy(), 0).andExpect(status().isOk());
        tasks.updateTask(f.member(), allAssigned.id(), statusChange(1));
        assertThat(tasks.getTask(f.member(), allAssigned.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED);
        assertThat(tasks.getTask(f.deputy(), allAssigned.id()).task().completionBlockReason())
                .isEqualTo(CompletionBlockReason.REVIEWER_IS_REQUESTER);
        assertThat(taskLogCount(leadersTask.id())).isZero();
    }

    @Test
    @DisplayName("대체 승인자 지정은 필수 UUID·버전과 CSRF를 검증한다")
    void validatesFallbackRequest() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.deputy());
        for (String body : List.of("{}", "{\"completionReviewerId\":\"bad\",\"expectedVersion\":0}",
                "{\"completionReviewerId\":null,\"expectedVersion\":0}",
                "{\"completionReviewerId\":\"" + f.reviewer() + "\",\"expectedVersion\":-1}")) {
            mvc.perform(patch("/api/tasks/" + task.id()).with(as(f.leader())).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(patch("/api/tasks/" + task.id()).with(as(f.leader()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completionReviewerId\":\"" + f.reviewer() + "\",\"expectedVersion\":0}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
    }

    @Test
    @DisplayName("배분으로 승인자가 부적격해지면 전체 변경을 거절하고 교체 승인자와 함께 저장하면 원자적으로 반영한다")
    void reassignmentRequiresValidReviewerAtomically() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.deputy());
        tasks.updateTask(f.leader(), task.id(), new UpdateTaskRequest(0L, null, null, null, null, null, null, null, f.reviewer()));
        when(clock.instant()).thenReturn(NOW.plusSeconds(30));
        List<TaskAssigneeRequest> assigned = List.of(new TaskAssigneeRequest(f.leader(), 25),
                new TaskAssigneeRequest(f.deputy(), 25), new TaskAssigneeRequest(f.reviewer(), 50));
        TaskResponse before = tasks.getTask(f.leader(), task.id()).task();
        assertThatThrownBy(() -> tasks.updateTask(f.leader(), task.id(),
                new UpdateTaskRequest(1L, "저장 금지", null, null, null, null, null, assigned, null)))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("INVALID_REVIEWER");
        assertThat(tasks.getTask(f.leader(), task.id()).task()).isEqualTo(before);
        assertThat(taskLogCount(task.id())).isEqualTo(1);
        TaskResponse changed = tasks.updateTask(f.leader(), task.id(),
                new UpdateTaskRequest(1L, null, null, null, null, null, null, assigned, f.member()));
        assertThat(changed.completionReviewerId()).isEqualTo(f.member());
        assertThat(changed.lastActivityAt().toInstant()).isEqualTo(NOW.plusSeconds(30));
        String after = jdbc.queryForObject("SELECT after_json::text FROM activity_logs WHERE action='TASK_UPDATED' AND target_id=? ORDER BY id DESC LIMIT 1",
                String.class, task.id());
        assertThat(after).contains(f.member().toString(), "completionReviewerId", "assignees");
    }

    @Test
    @DisplayName("같은 대체 승인자 재지정은 버전을 높이되 활동 시각을 보존한다")
    void sameFallbackDoesNotCountAsActivity() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.deputy());
        tasks.updateTask(f.leader(), task.id(), new UpdateTaskRequest(0L, null, null, null, null, null, null, null, f.reviewer()));
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        tasks.updateTask(f.leader(), task.id(), new UpdateTaskRequest(1L, null, null, null, null, null, null, null, f.reviewer()));
        TaskResponse updated = tasks.getTask(f.leader(), task.id()).task();
        assertThat(updated.version()).isEqualTo(2);
        assertThat(updated.lastActivityAt().toInstant()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("부리더는 변경 가능한 작업·배분을 완전 삭제하고 삭제 이력은 남기지 않는다")
    void physicallyDeletesTaskAndAssignmentsWithoutDeletionAudit() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        remove(f.member(), task.id(), "0").andExpect(status().isForbidden());
        remove(f.deputy(), task.id(), "0").andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE id=?", Long.class, task.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_assignments WHERE task_id=?", Long.class, task.id())).isZero();
        assertThat(taskLogCount(task.id())).isZero();
        remove(f.leader(), task.id(), "0").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
    }

    @Test
    @DisplayName("스페이스와 팀 행이 잠겨 있어도 작업 생성·수정·승인자 변경·삭제는 진행한다")
    void taskWritesDoNotWaitForSpaceOrTeamLocks() {
        Fixture f = fixture();
        var pool = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                spaceRepository.findByIdForUpdate(f.space().getId()).orElseThrow();
                teamRepository.findByIdForUpdate(f.team().id()).orElseThrow();
                var writes = pool.submit(() -> {
                    TaskResponse task = create(f, f.member());
                    tasks.updateTask(f.deputy(), task.id(), update(0, "수정", f.member()));
                    tasks.updateTask(f.member(), task.id(), new UpdateTaskRequest(1L, null, null, null, null, null, null, null, f.reviewer()));
                    tasks.deleteTask(f.deputy(), task.id(), 2L);
                    return jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE id=?", Long.class, task.id());
                });
                try {
                    assertThat(writes.get(5, TimeUnit.SECONDS)).isZero();
                } catch (Exception exception) {
                    throw new IllegalStateException("작업 쓰기가 스페이스·팀 잠금을 기다리면 안 됩니다", exception);
                }
            });
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("같은 스페이스의 다른 작업은 잠긴 작업을 기다리지 않는다")
    void differentTasksAreNotSerialized() {
        Fixture f = fixture();
        TaskResponse first = create(f, f.member());
        TaskResponse second = create(f, f.member());
        var pool = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                taskRepository.findByIdForUpdate(first.id()).orElseThrow();
                var edit = pool.submit(() -> tasks.updateTask(f.member(), second.id(), update(0, "다른 작업", f.member())));
                try {
                    assertThat(edit.get(5, TimeUnit.SECONDS).version()).isEqualTo(1L);
                } catch (Exception exception) {
                    throw new IllegalStateException("다른 작업의 수정이 잠금을 기다리면 안 됩니다", exception);
                }
            });
            assertThat(tasks.getTask(f.leader(), first.id()).task()).isEqualTo(first);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("작업 잠금 대기 후 확정된 최신 부리더 역할로 수정 권한을 검사한다")
    void rechecksRoleAfterWaitingForTaskLock() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        var pool = Executors.newSingleThreadExecutor();
        try {
            var edit = new TransactionTemplate(transactions).execute(tx -> {
                taskRepository.findByIdForUpdate(task.id()).orElseThrow();
                var waiting = pool.submit(() -> outcome(() ->
                        tasks.updateTask(f.deputy(), task.id(), update(0, "구 부리더", f.member()))));
                await().atMost(5, TimeUnit.SECONDS).until(() -> jdbc.queryForObject("""
                        SELECT COUNT(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'
                          AND query LIKE '%tasks%'
                        """, Long.class) > 0);
                teams.assignDeputy(f.leader(), f.team().id(), f.reviewer());
                return waiting;
            });
            assertThat(edit.get(5, TimeUnit.SECONDS)).isEqualTo("FORBIDDEN");
            assertThat(tasks.getTask(f.leader(), task.id()).task()).isEqualTo(task);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("확정 전 부리더 변경과 작업 수정은 직렬화하지 않고 권한 확인 시점 기준으로 처리한다")
    void taskAuthorizationUsesRoleAtValidationTime() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        var pool = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                teams.assignDeputy(f.leader(), f.team().id(), f.reviewer());
                var edit = pool.submit(() -> tasks.updateTask(f.deputy(), task.id(), update(0, "검증 시점 부리더", f.member())));
                try {
                    assertThat(edit.get(5, TimeUnit.SECONDS).version()).isEqualTo(1L);
                } catch (Exception exception) {
                    throw new IllegalStateException("작업 수정은 미확정 역할 변경을 기다리지 않습니다", exception);
                }
            });
            assertThat(outcome(() -> tasks.updateTask(f.deputy(), task.id(), update(1, "권한 상실", f.member()))))
                    .isEqualTo("FORBIDDEN");
        } finally {
            pool.shutdownNow();
        }
    }

    private Fixture fixture() {
        UUID manager = user("manager"), leader = user("leader"), deputy = user("deputy"),
                member = user("member"), reviewer = user("reviewer"), pending = user("pending"), outsider = user("outsider");
        Space space = spaces.createSpace(manager, "공간", "설명", OffsetDateTime.parse("2026-11-01T00:00:00Z"),
                OffsetDateTime.parse("2026-12-01T00:00:00Z"));
        spaces.updateTeamBuildingPeriod(manager, space.getId(), OffsetDateTime.parse("2026-10-02T00:00:00Z"),
                OffsetDateTime.parse("2026-10-04T00:00:00Z"), 0L);
        for (UUID id : List.of(leader, deputy, member, reviewer, pending)) {
            spaceMembers.save(new SpaceMembership(space.getId(), id, SpaceMemberRole.USER));
        }
        spaceMembers.save(new SpaceMembership(space.getId(), outsider, SpaceMemberRole.USER));
        teams.createTeam(outsider, space.getId(), "다른 팀");
        TeamDetailResponse team = teams.createTeam(leader, space.getId(), "팀");
        for (UUID id : List.of(deputy, member, reviewer)) {
            teamMembers.save(new TeamMembership(team.id(), space.getId(), id, TeamMembershipStatus.APPROVED));
        }
        teamMembers.save(new TeamMembership(team.id(), space.getId(), pending, TeamMembershipStatus.PENDING));
        teams.assignDeputy(leader, team.id(), deputy);
        return new Fixture(space, team, manager, leader, deputy, member, reviewer, pending, outsider);
    }

    private UUID user(String name) {
        return auth.login(new GoogleIdentity(name, name + "@example.com", name)).id();
    }

    private TaskResponse create(Fixture f, UUID... assignees) {
        UUID selected = List.of(f.leader(), f.deputy(), f.member(), f.reviewer()).stream()
                .filter(candidate -> !List.of(assignees).contains(candidate)).findFirst().orElse(f.leader());
        return tasks.createTask(f.leader(), f.team().id(), new CreateTaskRequest("작업", "설명", 3,
                (OffsetDateTime.parse("2026-01-01T00:00:00Z")).minusDays(1),
                OffsetDateTime.parse("2026-01-01T00:00:00Z"), IntStream.range(0, assignees.length)
                .mapToObj(i -> new TaskAssigneeRequest(assignees[i], i == assignees.length - 1
                        ? 100 - (assignees.length - 1) * (100 / assignees.length) : 100 / assignees.length)).toList(), selected));
    }

    private UpdateTaskRequest update(long version, String title, UUID assignee) {
        return new UpdateTaskRequest(version, title, null, null, null, null, null, List.of(new TaskAssigneeRequest(assignee, 100)), null);
    }

    private UpdateTaskRequest statusChange(long version) {
        return new UpdateTaskRequest(version, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null);
    }

    private ResultActions change(UUID actor, long task, String body) throws Exception {
        return mvc.perform(patch("/api/tasks/" + task).with(as(actor)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions remove(UUID actor, long task, String version) throws Exception {
        return mvc.perform(delete("/api/tasks/" + task).param("expectedVersion", version).with(as(actor)).with(csrf()));
    }

    private ResultActions reviewer(UUID actor, long task, UUID reviewer, long version) throws Exception {
        return mvc.perform(patch("/api/tasks/" + task).with(as(actor)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"completionReviewerId\":\"" + reviewer + "\",\"expectedVersion\":" + version + "}"));
    }

    private RequestPostProcessor as(UUID actor) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(actor.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private long taskLogCount(long id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE target_type='TASK' AND target_id=?", Long.class, id);
    }

    private List<String> concurrently(Callable<String> first, Callable<String> second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> { start.await(); return first.call(); });
            var b = pool.submit(() -> { start.await(); return second.call(); });
            start.countDown();
            return List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    private String outcome(Runnable action) {
        try {
            action.run();
            return "OK";
        } catch (ApiException exception) {
            return exception.getCode();
        }
    }

    private record Fixture(Space space, TeamDetailResponse team, UUID manager, UUID leader, UUID deputy, UUID member,
                           UUID reviewer, UUID pending, UUID outsider) {
    }
}
