package com.fairplay.task;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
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
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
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
import tools.jackson.databind.json.JsonMapper;

import static org.awaitility.Awaitility.await;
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
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired TaskRepository taskRepository;
    @Autowired SpaceRepository spaceRepository;
    @Autowired TeamRepository teamRepository;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @MockitoBean Clock clock;

    @BeforeEach
    void setTime() {
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        when(clock.instant()).thenReturn(NOW);
    }

    @ParameterizedTest
    @CsvSource({"30,1", "60,2", "90,3", "120,4", "180,6", "270,9", "2147483640,71582788"})
    @DisplayName("총 예상 투입시간은 30분마다 가중치 1로 계산하고 목록·상세·관리자 조회에 제공한다")
    void calculatesWeightFromTotalEstimatedMinutes(int estimatedMinutes, int expectedWeight) throws Exception {
        Fixture fixture = fixture();
        var response = mockMvc.perform(post("/api/teams/{id}/tasks", fixture.team().id())
                        .with(as(fixture.member())).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(estimatedTaskBody(fixture, estimatedMinutes)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.estimatedMinutes").value(estimatedMinutes))
                .andExpect(jsonPath("$.weight").value(expectedWeight))
                .andReturn().getResponse().getContentAsString();
        long taskId = jsonMapper.readTree(response).path("id").asLong();
        mockMvc.perform(get("/api/teams/{id}/tasks", fixture.team().id()).with(as(fixture.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].estimatedMinutes").value(estimatedMinutes));
        mockMvc.perform(get("/api/tasks/{id}", taskId).with(as(fixture.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.task.estimatedMinutes").value(estimatedMinutes));
        mockMvc.perform(get("/api/teams/{id}/members/{memberId}/contributions", fixture.team().id(), fixture.member())
                        .with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].estimatedMinutes").value(estimatedMinutes));
        mockMvc.perform(get("/api/teams/{id}/task-assignee-recommendations", fixture.team().id())
                        .param("count", "1").with(as(fixture.member())))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("예상 시간은 30분 이상 정수의 30분 배수이며 잘못된 수정으로 작업과 버전이 바뀌지 않는다")
    void rejectsInvalidEstimatedTime() throws Exception {
        Fixture fixture = fixture();
        TaskResponse task = create(fixture, fixture.member());
        TaskResponse original = taskQueryService.getTask(fixture.member(), task.id()).task();
        for (String minutes : List.of("0", "-30", "15", "31", "45", "2147483647")) {
            mockMvc.perform(post("/api/teams/{id}/tasks", fixture.team().id()).with(as(fixture.member())).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(estimatedTaskBody(fixture, 30).replace("\"estimatedMinutes\":30", "\"estimatedMinutes\":" + minutes)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TASK_ESTIMATED_MINUTES"));
            change(fixture.member(), task.id(), "{\"expectedVersion\":0,\"estimatedMinutes\":" + minutes + "}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TASK_ESTIMATED_MINUTES"));
        }
        for (String minutes : List.of("null", "true", "\"30\"", "30.0", "30.5", "[]", "{}", "2147483650")) {
            mockMvc.perform(post("/api/teams/{id}/tasks", fixture.team().id()).with(as(fixture.member())).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(estimatedTaskBody(fixture, 30).replace("\"estimatedMinutes\":30", "\"estimatedMinutes\":" + minutes)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            change(fixture.member(), task.id(), "{\"expectedVersion\":0,\"estimatedMinutes\":" + minutes + "}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(taskQueryService.getTask(fixture.member(), task.id()).task()).isEqualTo(original);
    }

    @Test
    @DisplayName("예상 시간 수정에는 현재 수정 권한·완료 잠금을 적용하고 공동 담당 배분으로 개인 작업량을 계산한다")
    void updatesEstimatedTimeAndApportionsTotalEffort() throws Exception {
        Fixture fixture = fixture();
        var task = taskCommandService.createTask(fixture.member(), fixture.team().id(),
                new CreateTaskRequest("공동 작업", "각자 한 시간씩 수행", 120,
                        LocalDateTime.of(2026, 10, 3, 21, 0), LocalDateTime.of(2026, 10, 10, 21, 0),
                        List.of(new TaskAssigneeRequest(fixture.member(), 50), new TaskAssigneeRequest(fixture.leader(), 50))));
        mockMvc.perform(get("/api/teams/{id}/my-work-summary", fixture.team().id()).with(as(fixture.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.teamTotalWeight").value(4))
                .andExpect(jsonPath("$.myAssignedWeight").value(2));
        change(fixture.otherMember(), task.id(), "{\"expectedVersion\":0,\"estimatedMinutes\":180}")
                .andExpect(status().isForbidden());
        change(fixture.member(), task.id(), "{\"expectedVersion\":0,\"estimatedMinutes\":180}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.weight").value(6))
                .andExpect(jsonPath("$.estimatedMinutes").value(180)).andExpect(jsonPath("$.version").value(1));
        mockMvc.perform(get("/api/teams/{id}/my-work-summary", fixture.team().id()).with(as(fixture.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.teamTotalWeight").value(6))
                .andExpect(jsonPath("$.myAssignedWeight").value(3));
        change(fixture.leader(), task.id(), "{\"expectedVersion\":0,\"estimatedMinutes\":240}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        jdbcTemplate.update("UPDATE tasks SET status='DONE', completed_at=? WHERE id=?", LocalDateTime.of(2026,10,4,12,0), task.id());
        change(fixture.member(), task.id(), "{\"expectedVersion\":1,\"estimatedMinutes\":240}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_LOCKED"));
        assertThat(taskQueryService.getTask(fixture.member(), task.id()).task().estimatedMinutes()).isEqualTo(180);
    }

    private String estimatedTaskBody(Fixture fixture, int estimatedMinutes) {
        return """
                {"title":"예상 시간 작업","description":"총 투입시간으로 계획합니다.","estimatedMinutes":%d,
                 "startAt":"2026-10-03T21:00:00","dueAt":"2026-10-10T21:00:00",
                 "assignees":[{"userId":"%s","allocationPercent":100}]}
                """.formatted(estimatedMinutes, fixture.member());
    }

    @Test
    @DisplayName("계획 시작일을 한국 시간으로 생성·조회하며 미래 시작일이어도 담당자는 작업을 진행한다")
    void createsAndReadsPlannedScheduleWithoutBlockingWork() throws Exception {
        Fixture fixture = fixture();
        var response = createScheduled(fixture, "\"startAt\":\"2026-10-10T18:00:00\",", "2026-10-12T09:00:00")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.startAt").value("2026-10-10T18:00:00"))
                .andReturn().getResponse().getContentAsString();
        long taskId = jsonMapper.readTree(response).get("id").asLong();
        mockMvc.perform(get("/api/teams/" + fixture.team().id() + "/tasks").with(as(fixture.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].startAt").value("2026-10-10T18:00:00"));
        mockMvc.perform(get("/api/tasks/" + taskId).with(as(fixture.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.task.startAt").value("2026-10-10T18:00:00"));
        mockMvc.perform(get("/api/teams/" + fixture.team().id() + "/members/" + fixture.member() + "/contributions")
                        .with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].startAt").value("2026-10-10T18:00:00"));
        change(fixture.member(), taskId, "{\"expectedVersion\":0,\"status\":\"IN_PROGRESS\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
    }

    @Test
    @DisplayName("생성은 계획 시작일 필수이며 오프셋 포함·잘못된 시각·마감 이후 시작을 저장하지 않는다")
    void rejectsInvalidCreationSchedule() throws Exception {
        Fixture fixture = fixture();
        for (String start : List.of("", "\"startAt\":null,", "\"startAt\":\"2026-10-10T00:00:00Z\",",
                "\"startAt\":\"invalid\",", "\"startAt\":\"2026-10-11T09:00:00\",")) {
            createScheduled(fixture, start, "2026-10-10T09:00:00")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(taskQueryService.getTasks(fixture.member(), fixture.team().id())).isEmpty();
        createScheduled(fixture, "\"startAt\":\"2026-01-01T09:00:00\",", "2026-01-01T09:00:00")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.startAt").value("2026-01-01T09:00:00"));
    }

    @Test
    @DisplayName("일정 수정은 저장된 반대쪽 날짜와 비교하며 실패 시 버전·내용·감사 기록을 보존한다")
    void validatesMergedScheduleAtomically() throws Exception {
        Fixture fixture = fixture();
        TaskResponse task = create(fixture, fixture.member());
        long logs = taskLogCount(task.id());
        TaskResponse before = taskQueryService.getTask(fixture.member(), task.id()).task();
        for (String fields : List.of("\"startAt\":\"2026-01-02T09:00:00\"", "\"dueAt\":\"2025-12-30T09:00:00\"")) {
            change(fixture.member(), task.id(), "{\"expectedVersion\":0,\"title\":\"저장하지 않을 제목\"," + fields + "}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            assertThat(taskQueryService.getTask(fixture.member(), task.id()).task()).isEqualTo(before);
            assertThat(taskLogCount(task.id())).isEqualTo(logs);
        }
        change(fixture.member(), task.id(), """
                {"expectedVersion":0,"startAt":"2026-01-02T09:00:00","dueAt":"2026-01-02T09:00:00"}
                """).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.startAt").value("2026-01-02T09:00:00"));
        change(fixture.member(), task.id(), "{\"expectedVersion\":1,\"title\":\"일정 유지\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.startAt").value("2026-01-02T09:00:00"));
    }

    @Test
    @DisplayName("계획 시작일 수정은 담당자·리더·팀원만 허용하고 버전과 완료 상태 잠금을 따른다")
    void appliesPermissionsVersionsAndStateLocksToStartAt() throws Exception {
        Fixture fixture = fixture();
        TaskResponse task = create(fixture, fixture.member());
        String fields = ",\"startAt\":\"2025-12-30T09:00:00\"}";
        for (UUID actor : List.of(fixture.otherMember(), fixture.manager())) {
            change(actor, task.id(), "{\"expectedVersion\":0" + fields)
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        long version = 0;
        for (UUID actor : List.of(fixture.member(), fixture.leader())) {
            change(actor, task.id(), "{\"expectedVersion\":" + version + fields).andExpect(status().isOk());
            version++;
        }
        change(fixture.member(), task.id(), "{\"expectedVersion\":0" + fields)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        for (String state : List.of("DONE")) {
            jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ?='DONE' THEN updated_at ELSE NULL END WHERE id=?", state, state, task.id());
            change(fixture.member(), task.id(), "{\"expectedVersion\":" + version + fields)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_LOCKED"));
        }
    }

    @Test
    @DisplayName("계획 시작일은 다른 필드 수정 시 유지되며 작업과 관리자 수행 조회에 동일하게 제공한다")
    void preservesPlannedStartWhenOtherFieldsChange() throws Exception {
        Fixture fixture = fixture();
        TaskResponse task = create(fixture, fixture.member());
        String plannedStart = jsonMapper.writeValueAsString(task.startAt()).replace("\"", "");
        change(fixture.member(), task.id(), "{\"expectedVersion\":0,\"title\":\"일정 유지\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.startAt").value(plannedStart));
        assertThat(taskQueryService.getTask(fixture.member(), task.id()).task().startAt().toInstant(ZoneOffset.ofHours(9)))
                .isEqualTo(task.startAt().toInstant(ZoneOffset.ofHours(9)));
        mockMvc.perform(get("/api/teams/" + fixture.team().id() + "/members/" + fixture.member() + "/contributions")
                        .with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].startAt").value(plannedStart));
        change(fixture.member(), task.id(), "{\"expectedVersion\":1,\"startAt\":\"2025-12-31T09:00:00\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.startAt").value("2025-12-31T09:00:00"));
    }

    private ResultActions createScheduled(Fixture fixture, String startField, String dueAt) throws Exception {
        return mockMvc.perform(post("/api/teams/" + fixture.team().id() + "/tasks").with(as(fixture.member())).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"title":"계획 작업","description":"작업의 수행 내용을 정리합니다.","estimatedMinutes":90,
                         %s "dueAt":"%s","assignees":[{"userId":"%s","allocationPercent":100}]}
                        """.formatted(startField, dueAt, fixture.member(), fixture.leader())));
    }

    @Test
    @DisplayName("리더·팀원·현재 담당자는 상세를 수정하고 현재 담당자만 상태를 변경한다")
    void separatesDetailsAndStatusPermissions() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        change(f.otherMember(), task.id(), "{\"expectedVersion\":0,\"title\":\"비담당 팀원 수정\"}")
                .andExpect(status().isForbidden());
        change(f.member(), task.id(), "{\"expectedVersion\":0,\"title\":\"담당자 수정\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        change(f.leader(), task.id(), "{\"expectedVersion\":1,\"status\":\"IN_PROGRESS\"}")
                .andExpect(status().isForbidden());
        change(f.member(), task.id(), "{\"expectedVersion\":1,\"status\":\"IN_PROGRESS\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
        change(f.leader(), task.id(), "{\"expectedVersion\":2,\"title\":\"리더 수정\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(3));
        change(f.leader(), task.id(), "{\"expectedVersion\":3,\"estimatedMinutes\":240}")
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("일반 담당자는 모든 작업 필드·상태·배분을 수정하고 자신을 제외하면 이후 수정 권한을 잃는다")
    void assigneeEditsAllFieldsAndLosesAccessAfterSelfRemoval() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        change(f.member(), task.id(), """
                {"expectedVersion":0,"title":"담당자 수정","description":"범위 변경","estimatedMinutes":150,
                 "startAt":"2026-09-01T09:00:00","dueAt":"2026-10-20T18:00:00","status":"IN_PROGRESS",
                 "assignees":[{"userId":"%s","allocationPercent":100}]}
                """.formatted(f.otherMember())).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("담당자 수정"))
                .andExpect(jsonPath("$.description").value("범위 변경"))
                .andExpect(jsonPath("$.weight").value(5))
                .andExpect(jsonPath("$.dueAt").value("2026-10-20T18:00:00"))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignees[0].userId").value(f.otherMember().toString()))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.lastActivityAt").value("2026-10-03T21:01:00"))
                .andExpect(jsonPath("$.completionBlockReason").value("NOT_ASSIGNEE"));
        for (String field : List.of("\"title\":\"재수정\"", "\"status\":\"TODO\"",
                "\"assignees\":[{\"userId\":\"" + f.member() + "\",\"allocationPercent\":100}]")) {
            change(f.member(), task.id(), "{\"expectedVersion\":1," + field + "}")
                    .andExpect(status().isForbidden());
        }
        String audit = jdbcTemplate.queryForObject("SELECT after_json::text FROM activity_logs WHERE action='TASK_UPDATED' AND target_id=? ORDER BY id DESC LIMIT 1",
                String.class, task.id());
        assertThat(audit).contains("title", "description", "weight", "dueAt", "assignees", "status");
        assertThat(jdbcTemplate.queryForObject("SELECT actor_id FROM activity_logs WHERE action='TASK_UPDATED' AND target_id=? ORDER BY id DESC LIMIT 1",
                UUID.class, task.id())).isEqualTo(f.member());
        change(f.otherMember(), task.id(), "{\"expectedVersion\":1,\"title\":\"새 담당자 수정\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
    }

    @Test
    @DisplayName("혼합 요청은 변경 전 담당자를 기준으로 권한을 검사하여 자신을 배정하는 우회를 막는다")
    void checksOriginalAssignmentsForMixedRequest() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        change(f.leader(), task.id(), """
                {"expectedVersion":0,"status":"IN_PROGRESS","assignees":[{"userId":"%s","allocationPercent":100}]}
                """.formatted(f.leader())).andExpect(status().isForbidden());
        assertThat(taskQueryService.getTask(f.leader(), task.id()).task()).isEqualTo(task);
        assertThat(taskLogCount(task.id())).isZero();
    }

    @Test
    @DisplayName("미승인 신청자·다른 팀원은 조회할 수 없고 MANAGER 단독은 작업을 변경할 수 없다")
    void restrictsReadsToMembersOrSpaceManagersAndPreservesWritePermissions() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        for (UUID actor : List.of(f.pending(), f.outsider())) {
            mockMvc.perform(get("/api/teams/" + f.team().id() + "/tasks").with(as(actor)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/tasks/" + task.id()).with(as(actor))).andExpect(status().isForbidden());
        }
        for (UUID actor : List.of(f.manager(), f.pending(), f.outsider())) {
            change(actor, task.id(), "{\"expectedVersion\":0,\"title\":\"변경\"}")
                    .andExpect(status().isForbidden());
            remove(actor, task.id(), "0").andExpect(status().isForbidden());
        }
        assertThat(taskQueryService.getTask(f.leader(), task.id()).task()).isEqualTo(task);
    }

    @Test
    @DisplayName("해당 스페이스 MANAGER는 팀 소속 없이 빈 보드·작업 내용·배분·산출물 요약·수행 설명을 조회한다")
    void spaceManagerReadsExistingTaskResponsesWithoutTeamMembership() throws Exception {
        Fixture f = fixture();
        mockMvc.perform(get("/api/teams/{teamId}/tasks", f.team().id()).with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        TaskResponse task = create(f, f.member());
        jdbcTemplate.update("UPDATE task_assignments SET contribution_description=?, contribution_updated_at=? WHERE task_id=? AND user_id=?",
                "조사 내용을 분석하고 보고서로 정리했습니다.", LocalDateTime.now(clock), task.id(), f.member());
        var deliverable = deliverableCommandService.createTextDeliverable(f.member(), f.team().id(), new CreateDeliverableRequest(
                task.id(), "조사 보고서", "결과 요약", "조사 결과와 주요 발견입니다."));

        mockMvc.perform(get("/api/teams/{teamId}/tasks", f.team().id()).with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(task.id()))
                .andExpect(jsonPath("$[0].title").value(task.title()))
                .andExpect(jsonPath("$[0].assignees[0].userId").value(f.member().toString()))
                .andExpect(jsonPath("$[0].completionBlockReason").value("NOT_ASSIGNEE"));
        mockMvc.perform(get("/api/tasks/{taskId}", task.id()).with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.task.id").value(task.id()))
                .andExpect(jsonPath("$.task.completionBlockReason").value("NOT_ASSIGNEE"))
                .andExpect(jsonPath("$.deliverableSummary[0].id").value(deliverable.id()))
                .andExpect(jsonPath("$.contributions[0].userId").value(f.member().toString()))
                .andExpect(jsonPath("$.contributions[0].contributionDescription").value("조사 내용을 분석하고 보고서로 정리했습니다."));
        mockMvc.perform(get("/api/tasks/{taskId}", task.id()).with(as(f.colleague())))
                .andExpect(status().isOk());
        assertThat(taskQueryService.getTask(f.manager(), task.id())).isEqualTo(taskQueryService.getTask(f.colleague(), task.id()));
    }

    @Test
    @DisplayName("다른 스페이스 관리자·일반 참여자는 조회할 수 없고 현재 MANAGER 역할을 잃으면 즉시 거절한다")
    void scopesManagerReadAccessToCurrentSpaceRole() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        UUID otherManager = user("otherManager");
        spaceService.createSpace(otherManager, "다른 공간", null, LocalDateTime.parse("2026-11-01T09:00:00"),
                LocalDateTime.parse("2026-12-01T09:00:00"));
        spaceMembershipRepository.save(new SpaceMembership(f.space().getId(), otherManager, SpaceMemberRole.USER));
        for (UUID actor : List.of(otherManager, f.outsider(), f.pending())) {
            mockMvc.perform(get("/api/teams/{teamId}/tasks", f.team().id()).with(as(actor)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            mockMvc.perform(get("/api/tasks/{taskId}", task.id()).with(as(actor)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        jdbcTemplate.update("UPDATE space_memberships SET role='USER' WHERE space_id=? AND user_id=?", f.space().getId(), f.manager());
        mockMvc.perform(get("/api/teams/{teamId}/tasks", f.team().id()).with(as(f.manager())))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/tasks/{taskId}", task.id()).with(as(f.manager())))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("관리자 읽기 추가에도 세션·없는 대상 오류와 작업 생성·수행 설명·추천 권한은 유지한다")
    void preservesAuthenticationNotFoundAndNonReadPermissions() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        mockMvc.perform(get("/api/teams/{teamId}/tasks", f.team().id())).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/tasks/{taskId}", task.id())).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/teams/{teamId}/tasks", Long.MAX_VALUE).with(as(f.manager())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mockMvc.perform(get("/api/tasks/{taskId}", Long.MAX_VALUE).with(as(f.manager())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        CreateTaskRequest request = new CreateTaskRequest("작업", "설명", 30, task.startAt(), task.dueAt(),
                List.of(new TaskAssigneeRequest(f.member(), 100)));
        mockMvc.perform(post("/api/teams/{teamId}/tasks", f.team().id()).with(as(f.manager())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/tasks/{taskId}/contribution", task.id()).with(as(f.manager())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":0,\"contributionDescription\":\"관리자는 팀원 설명을 대신 수정하지 않습니다.\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/teams/{teamId}/task-assignee-recommendations", f.team().id()).param("count", "1")
                        .with(as(f.manager())))
                .andExpect(status().isForbidden());
        assertThat(taskQueryService.getTask(f.leader(), task.id()).task()).isEqualTo(task);
    }

    @Test
    @DisplayName("관리자는 네 상태와 팀원 감소·FINAL 마감·삭제 동결 이후에도 작업을 읽을 수 있다")
    void managerReadsAcrossStatusesAndWorkRestrictions() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        for (TaskStatus taskStatus : TaskStatus.values()) {
            jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ?='DONE' THEN updated_at ELSE NULL END WHERE id=?",
                    taskStatus.name(), taskStatus.name(), task.id());
            mockMvc.perform(get("/api/tasks/{taskId}", task.id()).with(as(f.manager())))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.task.status").value(taskStatus.name()));
            mockMvc.perform(get("/api/teams/{teamId}/tasks", f.team().id()).with(as(f.manager())))
                    .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value(taskStatus.name()));
        }
        teamMembershipRepository.deleteAll(teamMembershipRepository.findByTeamIdAndStatus(f.team().id(), TeamMembershipStatus.APPROVED).stream()
                .filter(member -> !member.getUserId().equals(f.leader())).toList());
        teamDeletionService.createDeletionRequest(f.leader(), f.team().id());
        jdbcTemplate.update("INSERT INTO evaluation_rounds(space_id,type,status,opens_at,closes_at,version) VALUES (?,'FINAL','CLOSED',?,?,0)",
                f.space().getId(), LocalDateTime.now(clock).minusDays(2), LocalDateTime.now(clock).minusDays(1));
        mockMvc.perform(get("/api/teams/{teamId}/tasks", f.team().id()).with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(task.id()));
        mockMvc.perform(get("/api/tasks/{taskId}", task.id()).with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.task.id").value(task.id()));
    }

    @Test
    @DisplayName("수정 필드 생략은 보존하고 명시적 null은 모든 필드에서 거절한다")
    void rejectsExplicitNullButAllowsOmission() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader());
        for (String field : List.of("title", "description", "estimatedMinutes", "startAt", "dueAt", "status", "assignees")) {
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
        mockMvc.perform(delete("/api/tasks/" + task.id()).with(as(f.leader())).with(csrf()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        for (String version : List.of("-1", "wrong")) {
            remove(f.leader(), task.id(), version).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    @Test
    @DisplayName("오래된 버전은 수정·삭제에서 충돌하며 데이터와 기록을 추가하지 않는다")
    void staleRequestsHaveNoSideEffects() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.leader(), f.colleague());
        change(f.leader(), task.id(), "{\"expectedVersion\":0,\"title\":\"최신\"}").andExpect(status().isOk());
        TaskResponse latest = taskQueryService.getTask(f.leader(), task.id()).task();
        change(f.leader(), task.id(), "{\"expectedVersion\":0,\"title\":\"이전\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        remove(f.leader(), task.id(), "0").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        assertThat(taskQueryService.getTask(f.leader(), task.id()).task()).isEqualTo(latest);
        assertThat(taskLogCount(task.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("동일 버전의 동시 수정은 하나만 성공하며 담당자 배분과 감사 기록도 한 번 반영된다")
    void concurrentUpdatesOnlyOneWins() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        List<String> results = concurrently(
                () -> outcome(() -> taskCommandService.updateTask(f.leader(), task.id(), update(0, "첫 수정", f.member()))),
                () -> outcome(() -> taskCommandService.updateTask(f.leader(), task.id(), update(0, "둘째 수정", f.otherMember()))));
        assertThat(results).containsExactlyInAnyOrder("OK", "VERSION_CONFLICT");
        TaskResponse latest = taskQueryService.getTask(f.leader(), task.id()).task();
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
                () -> outcome(() -> taskCommandService.updateTask(f.leader(), task.id(), update(0, "수정", f.member()))),
                () -> outcome(() -> taskCommandService.deleteTask(f.leader(), task.id(), 0L)));
        assertThat(results).contains("OK");
        assertThat(results.stream().filter("OK"::equals).count()).isEqualTo(1);
        assertThat(results.stream().filter(value -> !value.equals("OK")).toList())
                .allMatch(value -> value.equals("VERSION_CONFLICT") || value.equals("TASK_NOT_FOUND"));
        long rows = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tasks WHERE id = ?", Long.class, task.id());
        assertThat(taskLogCount(task.id())).isEqualTo(rows);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM task_assignments WHERE task_id = ?", Long.class, task.id()))
                .isEqualTo(rows);
    }

    @Test
    @DisplayName("감사 기록 저장이 실패하면 작업 필드·배분·버전 변경을 모두 롤백한다")
    void auditFailureRollsBackTaskAndAssignments() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        jdbcTemplate.execute("ALTER TABLE activity_logs ADD CONSTRAINT reject_task_update CHECK (action <> 'TASK_UPDATED')");
        try {
            assertThatThrownBy(() -> taskCommandService.updateTask(f.leader(), task.id(), new UpdateTaskRequest(0L,
                    "롤백", null, null, null, null, null, List.of(new TaskAssigneeRequest(f.otherMember(), 100)), null)))
                    .isInstanceOf(RuntimeException.class);
            assertThat(taskQueryService.getTask(f.leader(), task.id()).task()).isEqualTo(task);
            assertThat(taskLogCount(task.id())).isZero();
        } finally {
            jdbcTemplate.execute("ALTER TABLE activity_logs DROP CONSTRAINT reject_task_update");
        }
    }

    @Test
    @DisplayName("변경한 필드만 감사 기록에 남기며 단순 조회와 같은 값 수정은 활동 시각을 바꾸지 않는다")
    void activityTimeTracksMeaningfulChanges() {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        assertThat(task.lastActivityAt()).isEqualTo(task.createdAt());
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        TaskResponse noOp = taskCommandService.updateTask(f.leader(), task.id(), new UpdateTaskRequest(0L, task.title(), null, null, null, null, null, null, null));
        assertThat(noOp.version()).isEqualTo(1);
        assertThat(noOp.lastActivityAt()).isEqualTo(task.lastActivityAt());
        assertThat(noOp.updatedAt().toInstant(ZoneOffset.ofHours(9))).isEqualTo(NOW.plusSeconds(60));
        TaskResponse changed = taskCommandService.updateTask(f.leader(), task.id(), new UpdateTaskRequest(1L, "새 제목", null, null, null, null, null, null, null));
        assertThat(changed.lastActivityAt().toInstant(ZoneOffset.ofHours(9))).isEqualTo(NOW.plusSeconds(60));
        when(clock.instant()).thenReturn(NOW.plusSeconds(120));
        assertThat(taskQueryService.getTask(f.member(), task.id()).task().lastActivityAt()).isEqualTo(changed.lastActivityAt());
        String before = jdbcTemplate.queryForObject("SELECT before_json::text FROM activity_logs WHERE action='TASK_UPDATED'"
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
        assertThat(taskQueryService.getTask(f.leader(), task.id()).task()).isEqualTo(task);
        assertThat(taskLogCount(task.id())).isZero();
    }

    @Test
    @DisplayName("보드는 생성 시각·ID 역순으로 안정 정렬하고 상세 조회는 산출물·수행 설명 정보를 빈 값으로 제공한다")
    void boardOrderAndDetailReflectCurrentDomains() throws Exception {
        Fixture f = fixture();
        TaskResponse first = create(f, f.member());
        TaskResponse second = create(f, f.leader());
        assertThat(taskQueryService.getTasks(f.member(), f.team().id())).extracting(TaskResponse::id)
                .containsExactly(second.id(), first.id());
        mockMvc.perform(get("/api/tasks/" + first.id()).with(as(f.member())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.task.id").value(first.id()))
                .andExpect(jsonPath("$.deliverableSummary").isEmpty())
                .andExpect(jsonPath("$.task.lastActivityAt").value("2026-10-03T21:00:00"));
        mockMvc.perform(get("/api/tasks/999999").with(as(f.member())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        mockMvc.perform(get("/api/tasks/" + first.id())).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/teams/999999/tasks").with(as(f.member())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
    }

    @Test
    @DisplayName("작업 생성은 승인 팀원 2명부터 허용하고 대기·거절 인원은 제외하며 실패 시 작업·배분을 저장하지 않는다")
    void requiresTwoApprovedMembersBeforeCreatingTask() {
        Fixture f = fixture();
        TeamDetailResponse solo = teamService.createTeam(f.manager(), f.space().getId(), "1인 팀");
        CreateTaskRequest request = new CreateTaskRequest("작업", "설명", 30,
                (LocalDateTime.parse("2026-01-01T09:00:00")).minusDays(1),
                LocalDateTime.parse("2026-01-01T09:00:00"), List.of(new TaskAssigneeRequest(f.manager(), 100)));
        assertThatThrownBy(() -> taskCommandService.createTask(f.manager(), solo.id(), request))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("INSUFFICIENT_TEAM_MEMBERS");
        assertThat(teamService.getTeamDetail(f.manager(), solo.id()).canCreateTask()).isFalse();
        UUID pendingUser = user("solo-pending");
        spaceMembershipRepository.save(new SpaceMembership(f.space().getId(), pendingUser, SpaceMemberRole.USER));
        TeamMembership pending = teamApplicationService.apply(pendingUser, solo.id());
        UUID rejectedUser = user("rejected");
        spaceMembershipRepository.save(new SpaceMembership(f.space().getId(), rejectedUser, SpaceMemberRole.USER));
        TeamMembership rejected = teamApplicationService.apply(rejectedUser, solo.id());
        teamApplicationService.decideApplication(f.manager(), rejected.getId(), TeamMembershipStatus.REJECTED);
        assertThatThrownBy(() -> taskCommandService.createTask(f.manager(), solo.id(), request))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("INSUFFICIENT_TEAM_MEMBERS");
        assertThat(teamService.getTeamDetail(f.manager(), solo.id()).approvedMemberCount()).isEqualTo(1);
        assertThat(teamService.getTeamDetail(pendingUser, solo.id()).canCreateTask()).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tasks", Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM task_assignments", Long.class)).isZero();

        teamApplicationService.decideApplication(f.manager(), pending.getId(), TeamMembershipStatus.APPROVED);
        assertThat(teamService.getTeamDetail(f.manager(), solo.id()).canCreateTask()).isTrue();
        assertThat(teamService.getTeamDetail(pendingUser, solo.id()).canCreateTask()).isTrue();
        assertThat(teamService.getTeamDetail(rejectedUser, solo.id()).canCreateTask()).isFalse();
        assertThat(taskCommandService.createTask(f.manager(), solo.id(), request).id()).isNotNull();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tasks", Long.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM task_assignments", Long.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("팀원는 변경 가능한 작업·배분을 완전 삭제하고 삭제 이력은 남기지 않는다")
    void physicallyDeletesTaskAndAssignmentsWithoutDeletionAudit() throws Exception {
        Fixture f = fixture();
        TaskResponse task = create(f, f.member());
        remove(f.member(), task.id(), "0").andExpect(status().isForbidden());
        remove(f.leader(), task.id(), "0").andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tasks WHERE id=?", Long.class, task.id())).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM task_assignments WHERE task_id=?", Long.class, task.id())).isZero();
        assertThat(taskLogCount(task.id())).isZero();
        remove(f.leader(), task.id(), "0").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
    }

    @Test
    @DisplayName("스페이스와 팀 행이 잠겨 있어도 작업 생성·수정·삭제는 진행한다")
    void taskWritesDoNotWaitForSpaceOrTeamLocks() {
        Fixture f = fixture();
        var pool = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(platformTransactionManager).executeWithoutResult(tx -> {
                spaceRepository.findByIdForUpdate(f.space().getId()).orElseThrow();
                teamRepository.findByIdForUpdate(f.team().id()).orElseThrow();
                var writes = pool.submit(() -> {
                    TaskResponse task = create(f, f.member());
                    taskCommandService.updateTask(f.leader(), task.id(), update(0, "수정", f.member()));
                    taskCommandService.deleteTask(f.leader(), task.id(), 1L);
                    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tasks WHERE id=?", Long.class, task.id());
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
            new TransactionTemplate(platformTransactionManager).executeWithoutResult(tx -> {
                taskRepository.findByIdForUpdate(first.id()).orElseThrow();
                var edit = pool.submit(() -> taskCommandService.updateTask(f.member(), second.id(), update(0, "다른 작업", f.member())));
                try {
                    assertThat(edit.get(5, TimeUnit.SECONDS).version()).isEqualTo(1L);
                } catch (Exception exception) {
                    throw new IllegalStateException("다른 작업의 수정이 잠금을 기다리면 안 됩니다", exception);
                }
            });
            assertThat(taskQueryService.getTask(f.leader(), first.id()).task()).isEqualTo(first);
        } finally {
            pool.shutdownNow();
        }
    }

    private Fixture fixture() {
        UUID manager = user("manager"), leader = user("leader"), colleague = user("colleague"),
                member = user("member"), otherMember = user("otherMember"), pending = user("pending"), outsider = user("outsider");
        Space space = spaceService.createSpace(manager, "공간", "설명", LocalDateTime.parse("2026-11-01T09:00:00"),
                LocalDateTime.parse("2026-12-01T09:00:00"));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), LocalDateTime.parse("2026-10-02T09:00:00"),
                LocalDateTime.parse("2026-10-04T09:00:00"), 0L);
        for (UUID id : List.of(leader, colleague, member, otherMember, pending)) {
            spaceMembershipRepository.save(new SpaceMembership(space.getId(), id, SpaceMemberRole.USER));
        }
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), outsider, SpaceMemberRole.USER));
        teamService.createTeam(outsider, space.getId(), "다른 팀");
        TeamDetailResponse team = teamService.createTeam(leader, space.getId(), "팀");
        for (UUID id : List.of(colleague, member, otherMember)) {
            teamMembershipRepository.save(new TeamMembership(team.id(), space.getId(), id, TeamMembershipStatus.APPROVED));
        }
        teamMembershipRepository.save(new TeamMembership(team.id(), space.getId(), pending, TeamMembershipStatus.PENDING));

        return new Fixture(space, team, manager, leader, colleague, member, otherMember, pending, outsider);
    }

    private UUID user(String name) {
        return authService.login(new GoogleIdentity(name, name + "@example.com", name)).id();
    }

    private TaskResponse create(Fixture f, UUID... assignees) {
        return taskCommandService.createTask(f.leader(), f.team().id(), new CreateTaskRequest("작업", "설명", 90,
                (LocalDateTime.parse("2026-01-01T09:00:00")).minusDays(1),
                LocalDateTime.parse("2026-01-01T09:00:00"), IntStream.range(0, assignees.length)
                .mapToObj(i -> new TaskAssigneeRequest(assignees[i], i == assignees.length - 1
                        ? 100 - (assignees.length - 1) * (100 / assignees.length) : 100 / assignees.length)).toList()));
    }

    private UpdateTaskRequest update(long version, String title, UUID assignee) {
        return new UpdateTaskRequest(version, title, null, null, null, null, null, List.of(new TaskAssigneeRequest(assignee, 100)), null);
    }

    private UpdateTaskRequest statusChange(long version) {
        return new UpdateTaskRequest(version, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null);
    }

    private ResultActions change(UUID actor, long task, String body) throws Exception {
        return mockMvc.perform(patch("/api/tasks/" + task).with(as(actor)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions remove(UUID actor, long task, String version) throws Exception {
        return mockMvc.perform(delete("/api/tasks/" + task).param("expectedVersion", version).with(as(actor)).with(csrf()));
    }

    private RequestPostProcessor as(UUID actor) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(actor.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private long taskLogCount(long id) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE target_type='TASK' AND target_id=?", Long.class, id);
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

    private record Fixture(Space space, TeamDetailResponse team, UUID manager, UUID leader, UUID colleague, UUID member,
                           UUID otherMember, UUID pending, UUID outsider) {
    }
}
