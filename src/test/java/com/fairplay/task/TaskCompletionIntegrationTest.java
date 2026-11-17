package com.fairplay.task;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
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
import com.fairplay.team.service.MyWorkSummaryService;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TaskCompletionIntegrationTest extends PostgresIntegrationTest {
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
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired MyWorkSummaryService myWorkSummaryService;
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

    @Test @DisplayName("단독 담당자도 본인 수행 설명과 연결 산출물을 갖춘 뒤 직접 완료한다")
    void requiresDescriptionAndLinkedDeliverable() throws Exception {
        TaskResponse task = create(member);
        assertThat(task.completionBlockReason()).isEqualTo(CompletionBlockReason.INVALID_TASK_STATE);
        transition(member, task.id(), TaskStatus.IN_PROGRESS);
        change(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "status", "DONE"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTRIBUTION_DESCRIPTION_REQUIRED"));
        describe(member, task.id(), "수행 내용을 작성하고 결과를 확인했습니다.");
        assertThat(current(task.id()).completionBlockReason()).isEqualTo(CompletionBlockReason.DELIVERABLE_REQUIRED);
        material(task.id());
        assertThat(current(task.id()).completionBlockReason()).isNull();
        change(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "status", "DONE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.completedAt").value("2026-10-20T12:00:00"));
    }

    @Test @DisplayName("공동 담당자의 수행 설명은 전원 필수이며 팀 공용 산출물은 완료 조건을 대신하지 않는다")
    void requiresEveryAssigneeAndTaskLinkedMaterial() throws Exception {
        TaskResponse task = create(member, colleague);
        transition(member, task.id(), TaskStatus.IN_PROGRESS);
        describe(member, task.id(), "자료의 내용과 결과를 작성했습니다.");
        material(task.id());
        assertThat(current(task.id()).completionBlockReason()).isEqualTo(CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED);
        describe(colleague, task.id(), "제출 자료를 확인하고 누락을 보완했습니다.");
        transition(colleague, task.id(), TaskStatus.DONE);
        assertThat(current(task.id()).status()).isEqualTo(TaskStatus.DONE);
        TaskResponse withoutLinked = create(member);
        transition(member, withoutLinked.id(), TaskStatus.IN_PROGRESS);
        describe(member, withoutLinked.id(), "공통 자료와 결과를 확인했습니다.");
        material(null);
        assertThat(current(withoutLinked.id()).completionBlockReason()).isEqualTo(CompletionBlockReason.DELIVERABLE_REQUIRED);
    }

    @Test @DisplayName("작업 보드는 각 작업의 담당자·수행 설명·연결 산출물에 따라 완료 가능 여부를 표시한다")
    void listsCompletionReasonsForEachBoardTask() throws Exception {
        // given
        TaskResponse ready = ready();
        TaskResponse missingDeliverable = create(member);
        transition(member, missingDeliverable.id(), TaskStatus.IN_PROGRESS);
        describe(member, missingDeliverable.id(), "작업 결과를 확인했습니다.");
        material(null);
        TaskResponse missingDescription = create(member, colleague);
        transition(member, missingDescription.id(), TaskStatus.IN_PROGRESS);
        describe(member, missingDescription.id(), "담당한 결과를 확인했습니다.");
        TaskResponse unassigned = create(colleague);

        // when
        List<TaskResponse> board = taskQueryService.getTasks(member, teamId);

        // then
        assertThat(board).extracting(TaskResponse::id, TaskResponse::completionBlockReason).containsExactlyInAnyOrder(
                tuple(ready.id(), null),
                tuple(missingDeliverable.id(), CompletionBlockReason.DELIVERABLE_REQUIRED),
                tuple(missingDescription.id(), CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED),
                tuple(unassigned.id(), CompletionBlockReason.NOT_ASSIGNEE));
    }

    @Test @DisplayName("완료 후 수정은 REVISING으로 구분하고 내용과 설명을 유지하며 재완료 시각을 새로 기록한다")
    void reopensAndRecompletesWithoutDuplicatingContribution() throws Exception {
        TaskResponse task = ready();
        transition(member, task.id(), TaskStatus.DONE);
        assertThat(myWorkSummaryService.getMyWorkSummary(member, teamId).teamDoneWeight()).isEqualByComparingTo("3");
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        TaskResponse reopened = transition(member, task.id(), TaskStatus.REVISING);
        assertThat(reopened.completedAt()).isNull();
        assertThat(reopened.title()).isEqualTo(task.title());
        assertThat(taskQueryService.getTask(member, task.id()).contributions()).singleElement()
                .satisfies(contribution -> assertThat(contribution.contributionDescription()).isNotBlank());
        assertThat(taskQueryService.getTask(member, task.id()).deliverableSummary()).hasSize(1);
        assertThat(myWorkSummaryService.getMyWorkSummary(member, teamId).teamDoneWeight()).isZero();
        change(member, task.id(), Map.of("expectedVersion", reopened.version(), "title", "보완한 결과"))
                .andExpect(status().isOk());
        when(clock.instant()).thenReturn(START.plusSeconds(120));
        TaskResponse done = transition(member, task.id(), TaskStatus.DONE);
        assertThat(done.completedAt().toInstant(ZoneOffset.ofHours(9))).isEqualTo(START.plusSeconds(120));
        assertThat(myWorkSummaryService.getMyWorkSummary(member, teamId).teamDoneWeight()).isEqualByComparingTo("3");
    }

    @Test @DisplayName("완료·재수정은 현재 담당자만 수행하고 비담당 리더와 관리자는 대신 처리하지 못한다")
    void restrictsStatusChangesToCurrentAssignees() throws Exception {
        TaskResponse task = ready();
        for (UUID actor : List.of(leader, colleague, manager)) {
            change(actor, task.id(), Map.of("expectedVersion", task.version(), "status", "DONE"))
                    .andExpect(status().isForbidden());
        }
        transition(member, task.id(), TaskStatus.DONE);
        for (UUID actor : List.of(leader, colleague, manager)) {
            change(actor, task.id(), Map.of("expectedVersion", current(task.id()).version(), "status", "REVISING"))
                    .andExpect(status().isForbidden());
        }
        transition(member, task.id(), TaskStatus.REVISING);
        change(leader, task.id(), Map.of("expectedVersion", current(task.id()).version(), "description", "리더가 내용을 보완합니다."))
                .andExpect(status().isOk());
    }

    @Test @DisplayName("할 일에서 완료·재수정으로 건너뛰거나 수정 중을 최초 진행으로 되돌리는 전환을 거절한다")
    void rejectsInvalidTransitionsAndMixedCompletionUpdates() throws Exception {
        TaskResponse task = create(member);
        for (String target : List.of("DONE", "REVISING")) change(member, task.id(), Map.of("expectedVersion", 0, "status", target))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        transition(member, task.id(), TaskStatus.IN_PROGRESS);
        describe(member, task.id(), "결과를 작성하고 세부 내용을 확인했습니다."); material(task.id());
        change(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "status", "DONE", "title", "동시 수정"))
                .andExpect(status().isBadRequest());
        transition(member, task.id(), TaskStatus.DONE);
        for (String target : List.of("TODO", "IN_PROGRESS", "DONE")) change(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "status", target))
                .andExpect(status().isBadRequest());
        transition(member, task.id(), TaskStatus.REVISING);
        for (String target : List.of("TODO", "IN_PROGRESS")) change(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "status", target))
                .andExpect(status().isBadRequest());
    }

    @Test @DisplayName("완료 작업의 내용과 수행 설명은 잠그며 오래된 버전의 재수정은 상태와 완료 시각을 보존한다")
    void locksDoneAndRejectsStaleRevision() throws Exception {
        TaskResponse done = transition(member, ready().id(), TaskStatus.DONE);
        change(leader, done.id(), Map.of("expectedVersion", done.version(), "title", "직접 수정"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_LOCKED"));
        mockMvc.perform(patch("/api/tasks/{taskId}/contribution", done.id()).with(as(member)).with(csrf())
                        .contentType("application/json").content(jsonMapper.writeValueAsString(Map.of("expectedVersion", done.version(), "contributionDescription", "완료 후 직접 수정하려고 합니다."))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_LOCKED"));
        change(member, done.id(), Map.of("expectedVersion", done.version() - 1, "status", "REVISING"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        assertThat(current(done.id())).isEqualTo(done);
    }

    @Test @DisplayName("수행 설명은 본인만 작성하며 10자·1000자 경계와 명시적 null 비움을 처리한다")
    void validatesContributionOwnershipAndBounds() throws Exception {
        TaskResponse task = create(member);
        for (String text : List.of("", " ", "가".repeat(9), "가".repeat(1001))) {
            contribute(member, task.id(), Map.of("expectedVersion", current(task.id()).version(), "contributionDescription", text))
                    .andExpect(status().isBadRequest());
        }
        for (UUID actor : List.of(leader, colleague, manager)) contribute(actor, task.id(), Map.of("expectedVersion", 0, "contributionDescription", "가".repeat(10)))
                .andExpect(status().isForbidden());
        describe(member, task.id(), "가".repeat(10)); describe(member, task.id(), "나".repeat(1000));
        mockMvc.perform(patch("/api/tasks/{taskId}/contribution", task.id()).with(as(member)).with(csrf())
                        .contentType("application/json").content("{\"expectedVersion\":" + current(task.id()).version() + ",\"contributionDescription\":null}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.contributionDescription").isEmpty());
    }

    @Test @DisplayName("담당 변경은 유지자의 수행 설명을 보존하고 신규 담당자는 빈 설명으로 시작한다")
    void preservesDescriptionsForRetainedAssignees() throws Exception {
        TaskResponse task = ready();
        String description = taskQueryService.getTask(member, task.id()).contributions().get(0).contributionDescription();
        taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(task.version(), null, null, null, null, null, null,
                List.of(new TaskAssigneeRequest(member, 50), new TaskAssigneeRequest(colleague, 50)), null));
        assertThat(taskQueryService.getTask(member, task.id()).contributions()).filteredOn(value -> value.userId().equals(member))
                .singleElement().satisfies(value -> assertThat(value.contributionDescription()).isEqualTo(description));
        assertThat(taskQueryService.getTask(member, task.id()).contributions()).filteredOn(value -> value.userId().equals(colleague))
                .singleElement().satisfies(value -> assertThat(value.contributionDescription()).isNull());
        assertThat(current(task.id()).completionBlockReason()).isEqualTo(CompletionBlockReason.CONTRIBUTION_DESCRIPTION_REQUIRED);
        taskCommandService.updateTask(leader, task.id(), new UpdateTaskRequest(current(task.id()).version(), null, null, null, null, null, null,
                List.of(new TaskAssigneeRequest(colleague, 100)), null));
        assertThat(taskQueryService.getTask(colleague, task.id()).contributions()).singleElement()
                .satisfies(value -> assertThat(value.userId()).isEqualTo(colleague));
    }

    @Test @DisplayName("FINAL 마감은 완료와 완료 후 재수정을 차단하며 기존 완료 결과를 조회할 수 있다")
    void blocksCompletionAndRevisionAtFinalDeadline() throws Exception {
        TaskResponse ready = ready(), done = transition(member, ready().id(), TaskStatus.DONE);
        evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now().plusHours(2), now().plusHours(3)));
        var finalRound = evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, now().plusHours(3), now().plusHours(4)));
        when(clock.instant()).thenReturn(finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)));
        change(member, ready.id(), Map.of("expectedVersion", ready.version(), "status", "DONE"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_WORK_CLOSED"));
        change(member, done.id(), Map.of("expectedVersion", done.version(), "status", "REVISING"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_WORK_CLOSED"));
        mockMvc.perform(get("/api/tasks/{taskId}", done.id()).with(as(member))).andExpect(status().isOk());
    }

    @Test @DisplayName("삭제 동의 중에는 완료·재수정을 동결하고 댓글과 무관한 현재 작업 조회는 유지한다")
    void freezesCompletionAndRevisionDuringTeamDeletion() throws Exception {
        TaskResponse active = ready(), done = transition(member, ready().id(), TaskStatus.DONE);
        teamDeletionService.createDeletionRequest(leader, teamId);
        for (TaskResponse task : List.of(active, done)) change(member, task.id(), Map.of("expectedVersion", task.version(),
                "status", task.status() == TaskStatus.DONE ? "REVISING" : "DONE"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_DELETION_IN_PROGRESS"));
    }

    @Test @DisplayName("같은 버전의 동시 완료는 하나만 성공하고 완료 분량을 한 번만 집계한다")
    void completesOnceUnderConcurrentRequests() throws Exception {
        TaskResponse task = ready();
        CountDownLatch start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        Callable<String> complete = () -> {
            start.await(5, TimeUnit.SECONDS);
            try { taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(task.version(), null, null, null, null, null, TaskStatus.DONE, null, null)); return "DONE"; }
            catch (ApiException failure) { return failure.getCode(); }
        };
        try {
            var first = executor.submit(complete); var second = executor.submit(complete); start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("DONE", "VERSION_CONFLICT");
            assertThat(myWorkSummaryService.getMyWorkSummary(member, teamId).teamDoneWeight()).isEqualByComparingTo("3");
        } finally { executor.shutdownNow(); }
    }

    @Test @DisplayName("마지막 산출물 삭제와 완료가 경합해도 산출물 없는 완료 작업을 만들지 않는다")
    void serializesLastDeliverableRemovalWithCompletion() throws Exception {
        TaskResponse task = ready();
        var material = taskQueryService.getTask(member, task.id()).deliverableSummary().get(0);
        CountDownLatch start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var completion = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(task.version(), null, null, null, null, null, TaskStatus.DONE, null, null));
                    return "DONE";
                } catch (ApiException failure) { return failure.getCode(); }
            });
            var removal = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try { deliverableCommandService.delete(member, material.id(), material.version()); return "DELETED"; }
                catch (ApiException failure) { return failure.getCode(); }
            });
            start.countDown();
            String completionResult = completion.get(10, TimeUnit.SECONDS);
            String removalResult = removal.get(10, TimeUnit.SECONDS);
            if (completionResult.equals("DONE")) {
                assertThat(removalResult).isEqualTo("TASK_LOCKED");
                assertThat(taskQueryService.getTask(member, task.id()).deliverableSummary()).hasSize(1);
            } else {
                assertThat(completionResult).isEqualTo("VERSION_CONFLICT");
                assertThat(removalResult).isEqualTo("DELETED");
                assertThat(current(task.id()).status()).isEqualTo(TaskStatus.IN_PROGRESS);
            }
        } finally { executor.shutdownNow(); }
    }

    private TaskResponse ready() throws Exception {
        TaskResponse task = create(member); transition(member, task.id(), TaskStatus.IN_PROGRESS);
        describe(member, task.id(), "작업의 수행 내용과 결과를 작성했습니다."); material(task.id());
        return current(task.id());
    }
    private TaskResponse create(UUID... assignees) {
        return taskCommandService.createTask(member, teamId, new CreateTaskRequest("결과 정리", "작업 내용을 보고서로 정리합니다.", 90,
                now(), now().plusDays(1), java.util.Arrays.stream(assignees)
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
