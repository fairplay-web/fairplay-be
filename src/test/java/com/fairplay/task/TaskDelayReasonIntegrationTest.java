package com.fairplay.task;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.CompletionBlockReason;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TaskDelayReasonIntegrationTest extends PostgresIntegrationTest {
    private static final Instant START = Instant.parse("2026-10-20T03:00:00Z");
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired EvaluationRoundService evaluationRoundService;
    @MockitoBean Clock clock;
    UUID manager, leader, member, colleague;
    Long spaceId, teamId;

    @BeforeEach
    void prepareTeam() {
        when(clock.instant()).thenReturn(START);
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        manager = user(); leader = user(); member = user(); colleague = user();
        var space = spaceService.createSpace(manager, "완료 계약", null, now().plusDays(10), now().plusDays(20));
        spaceId = space.getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, now().minusDays(1), now().plusHours(1), space.getVersion());
        for (UUID userId : List.of(leader, member, colleague)) spaceMembershipRepository.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER));
        teamId = teamService.createTeam(leader, spaceId, "팀").id();
        for (UUID userId : List.of(member, colleague)) teamApplicationService.decideApplication(leader, teamApplicationService.apply(userId, teamId).getId(),
                TeamMembershipStatus.APPROVED);
    }

    @Test @DisplayName("일정은 할 일에서만 변경하고 진행 중에서 할 일로 돌아가지 않는다")
    void locksScheduleAfterStarting() throws Exception {
        var task = create(member);
        change(member, task.id(), Map.of("expectedVersion", task.version(), "dueAt", now().plusDays(2)))
                .andExpect(status().isOk());
        transition(member, task.id(), TaskStatus.IN_PROGRESS);
        long version = current(task.id()).version();
        change(member, task.id(), Map.of("expectedVersion", version, "status", "TODO"))
                .andExpect(status().isBadRequest());
        for (UUID actor : List.of(member, leader)) {
            change(actor, task.id(), Map.of("expectedVersion", version, "dueAt", now().plusDays(3)))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_SCHEDULE_LOCKED"));
            change(actor, task.id(), Map.of("expectedVersion", version, "startAt", now().minusDays(1)))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_SCHEDULE_LOCKED"));
        }
        change(member, task.id(), Map.of("expectedVersion", version, "title", "변경한 제목", "dueAt", current(task.id()).dueAt()))
                .andExpect(status().isOk());
        assertThat(current(task.id()).dueAt()).isEqualTo(now().plusDays(2));
    }

    @Test @DisplayName("지연된 작업은 사유 없이는 완료되지 않고 사유와 완료를 원자적으로 저장한다")
    void requiresReasonAndCompletesAtomically() throws Exception {
        var task = ready();
        when(clock.instant()).thenReturn(START.plusSeconds(86401));
        long version = current(task.id()).version();
        assertThat(current(task.id()).completionBlockReason()).isEqualTo(CompletionBlockReason.DELAY_REASON_REQUIRED);
        change(member, task.id(), Map.of("expectedVersion", version, "status", "DONE"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DELAY_REASON_REQUIRED"));
        assertThat(current(task.id()).version()).isEqualTo(version);
        change(member, task.id(), Map.of("expectedVersion", version, "status", "DONE", "delayReason", "  추가 자료 확인으로 늦어졌습니다.  "))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"));
        var detail = taskQueryService.getTask(member, task.id());
        assertThat(detail.delayReason().text()).isEqualTo("추가 자료 확인으로 늦어졌습니다.");
        assertThat(detail.delayReason().authorId()).isEqualTo(member);
        assertThat(detail.delayReason().authorName()).isNotBlank();
        assertThat(detail.delayReason().updatedAt()).isEqualTo(now());
        assertThat(detail.task().version()).isEqualTo(version + 1);
        assertThat(taskQueryService.getTask(manager, task.id()).delayReason()).isEqualTo(detail.delayReason());
        change(member, task.id(), Map.of("expectedVersion", detail.task().version(), "delayReason", "완료 후 변경"))
                .andExpect(status().isConflict());
        transition(member, task.id(), TaskStatus.REVISING);
        change(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "dueAt", now().plusDays(3)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_SCHEDULE_LOCKED"));
        assertThat(taskQueryService.getTask(member, task.id()).delayReason()).isEqualTo(detail.delayReason());
        transition(member, task.id(), TaskStatus.DONE);
    }

    @Test @DisplayName("사유는 현재 담당자만 작성하며 저장 후 공동 담당자가 완료할 수 있다")
    void sharesReasonWithCoAssignees() throws Exception {
        var task = create(member, colleague);
        transition(member, task.id(), TaskStatus.IN_PROGRESS);
        describe(member, task.id(), "담당한 내용을 검증하고 작성했습니다.");
        describe(colleague, task.id(), "검증과 보고서 정리를 수행했습니다.");
        material(task.id());
        when(clock.instant()).thenReturn(START.plusSeconds(86401));
        for (UUID actor : List.of(leader, manager)) {
            change(actor, task.id(), Map.of("expectedVersion", current(task.id()).version(), "delayReason", "사유"))
                    .andExpect(status().isForbidden());
        }
        change(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "delayReason", "검증에 시간이 걸렸습니다."))
                .andExpect(status().isOk());
        assertThat(current(task.id()).completionBlockReason()).isNull();
        change(colleague, task.id(), Map.of("expectedVersion", current(task.id()).version(), "delayReason", "자료 수집과 검증이 늦어졌습니다."))
                .andExpect(status().isOk());
        assertThat(taskQueryService.getTask(leader, task.id()).delayReason().authorId()).isEqualTo(colleague);
        transition(colleague, task.id(), TaskStatus.DONE);
    }

    @Test @DisplayName("사유 입력이 있어도 수행 설명과 산출물 조건을 충족하지 못하면 전체 요청을 보존한다")
    void preservesOtherCompletionConditions() throws Exception {
        var task = create(member);
        transition(member, task.id(), TaskStatus.IN_PROGRESS);
        when(clock.instant()).thenReturn(START.plusSeconds(86401));
        long version = current(task.id()).version();
        change(member, task.id(), Map.of("expectedVersion", version, "status", "DONE", "delayReason", "검증 지연"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTRIBUTION_DESCRIPTION_REQUIRED"));
        assertThat(taskQueryService.getTask(member, task.id()).delayReason()).isNull();
        assertThat(current(task.id()).version()).isEqualTo(version);
    }

    @Test @DisplayName("사유는 마감 후 진행 중·수정 중에서만 작성하고 공백·초과 길이·명시적 null을 거절한다")
    void validatesReasonInputAndTiming() throws Exception {
        var task = ready();
        change(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "delayReason", "미리 입력"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DELAY_REASON_NOT_ALLOWED"));
        when(clock.instant()).thenReturn(START.plusSeconds(86401));
        for (String text : List.of("   ", "가".repeat(501))) change(member, task.id(),
                Map.of("expectedVersion", current(task.id()).version(), "delayReason", text)).andExpect(status().isBadRequest());
        var body = new HashMap<String,Object>();
        body.put("expectedVersion", current(task.id()).version()); body.put("delayReason", null);
        change(member, task.id(), body).andExpect(status().isBadRequest());
        change(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "delayReason", "  " + "가".repeat(500) + "  "))
                .andExpect(status().isOk());
    }

    @Test @DisplayName("마감 정각에는 지연 사유 없이 완료하고 FINAL 마감 이후에는 사유로 우회하지 못한다")
    void respectsDeadlineBoundaries() throws Exception {
        var task = ready();
        when(clock.instant()).thenReturn(START.plusSeconds(86400));
        transition(member, task.id(), TaskStatus.DONE);
        assertThat(taskQueryService.getTask(member, task.id()).delayReason()).isNull();
        var late = ready();
        evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now().plusHours(2), now().plusHours(3)));
        evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, now().plusHours(3), now().plusHours(4)));
        when(clock.instant()).thenReturn(START.plusSeconds(3 * 86400));
        change(member, late.id(), Map.of("expectedVersion", late.version(), "status", "DONE", "delayReason", "추가 검증 지연"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_WORK_CLOSED"));
        assertThat(taskQueryService.getTask(member, late.id()).delayReason()).isNull();
    }

    private TaskResponse ready() throws Exception {
        TaskResponse task = create(member); transition(member, task.id(), TaskStatus.IN_PROGRESS);
        describe(member, task.id(), "작업의 수행 내용과 결과를 작성했습니다."); material(task.id());
        return current(task.id());
    }
    private TaskResponse create(UUID... assignees) {
        return taskCommandService.createTask(member, teamId, new CreateTaskRequest("결과 정리", "작업 내용을 보고서로 정리합니다.", 90,
                now(), now().plusDays(1), Arrays.stream(assignees)
                        .map(id -> new TaskAssigneeRequest(id, 100 / assignees.length)).toList()));
    }
    private void material(Long taskId) {
        deliverableCommandService.createTextDeliverable(member, teamId, new CreateDeliverableRequest(taskId, "결과", null, "작업 결과를 정리했습니다."));
    }
    private TaskResponse transition(UUID actor, Long taskId, TaskStatus target) {
        return taskCommandService.updateTask(actor, taskId, new UpdateTaskRequest(current(taskId).version(), null, null, null, null, null, target, null, null));
    }
    private TaskResponse current(Long taskId) { return taskQueryService.getTask(member, taskId).task(); }
    private ResultActions change(UUID actor, Long taskId, Map<String, ?> body) throws Exception {
        return mockMvc.perform(patch("/api/tasks/{taskId}", taskId).with(as(actor)).with(csrf()).contentType("application/json").content(jsonMapper.writeValueAsString(body)));
    }
    private ResultActions contribute(UUID actor, Long taskId, Map<String, ?> body) throws Exception {
        return mockMvc.perform(patch("/api/tasks/{taskId}/contribution", taskId).with(as(actor)).with(csrf()).contentType("application/json").content(jsonMapper.writeValueAsString(body)));
    }
    private void describe(UUID actor, Long taskId, String description) throws Exception {
        contribute(actor, taskId, Map.of("expectedVersion", current(taskId).version(), "contributionDescription", description)).andExpect(status().isOk());
    }
    private UUID user() { String id = UUID.randomUUID().toString(); return authService.login(new GoogleIdentity(id, id + "@example.com", id)).id(); }
    private LocalDateTime now() { return LocalDateTime.now(clock); }
    private RequestPostProcessor as(UUID userId) { return authentication(new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of())); }
}
