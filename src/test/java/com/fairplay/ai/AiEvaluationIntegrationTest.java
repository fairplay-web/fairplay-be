package com.fairplay.ai;

import com.fairplay.ai.client.EvaluationClient;
import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.client.EvaluationInput;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.dto.AiEvaluationResponse.Status;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.service.AiEvaluationExecutionService;
import com.fairplay.ai.service.AiEvaluationService;
import com.fairplay.ai.service.AiEvaluationWorker;
import com.fairplay.ai.service.EvaluationResultValidator;
import com.fairplay.approval.service.ApprovalService;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import com.fairplay.team.service.TeamLifecycleGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"app.ai.enabled=true", "app.ai.model=test-model-v1", "app.ai.supported-extensions=txt,md,pdf,doc,docx",
        "app.ai.scheduling-enabled=false", "app.ai.request-timeout=1s", "app.ai.lease-duration=60s"})
@AutoConfigureMockMvc
class AiEvaluationIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-07T00:00:00Z");
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired TeamMembershipRepository members;
    @Autowired TaskService tasks;
    @Autowired DeliverableService deliverables;
    @Autowired LocalFileStore files;
    @Autowired ApprovalService approvals;
    @Autowired AiEvaluationService evaluations;
    @Autowired AiEvaluationWorker worker;
    @Autowired AiEvaluationExecutionService executions;
    @Autowired EvaluationResultValidator validator;
    @Autowired JdbcTemplate jdbc;
    @Autowired TeamLifecycleGuard lifecycleGuard;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean Clock clock;
    @MockitoBean EvaluationClient client;
    @MockitoSpyBean AiEvaluationProperties properties;
    private Long spaceId, teamId;
    private UUID manager, leader, assignee, reviewer, ordinary, pending, outsider;

    @BeforeEach void prepare() {
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(NOW);
        manager = user("manager"); leader = user("leader"); assignee = user("assignee");
        reviewer = user("reviewer"); ordinary = user("ordinary"); pending = user("pending"); outsider = user("outsider");
        var space = spaces.createSpace(manager, "평가 공간", null, at("2026-10-01T00:00:00Z"), at("2026-12-01T00:00:00Z"));
        spaceId = space.getId();
        spaces.updateTeamBuildingPeriod(manager, spaceId, at("2026-10-06T00:00:00Z"), at("2026-10-09T00:00:00Z"), 0L);
        for (UUID userId : List.of(leader, assignee, reviewer, ordinary, pending)) {
            spaceMembers.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER));
        }
        teamId = teams.createTeam(leader, spaceId, "팀").getId();
        for (UUID userId : List.of(assignee, reviewer, ordinary)) {
            members.save(new TeamMembership(teamId, spaceId, userId, TeamMembershipStatus.APPROVED));
        }
        members.save(new TeamMembership(teamId, spaceId, pending, TeamMembershipStatus.PENDING));
    }
    @Test @DisplayName("승인은 PENDING 평가·아웃박스를 함께 만들고 반복 승인은 중복하지 않는다")
    void reservesAtomicallyAndIdempotently() {
        Long taskId = approvedTask();
        var evaluation = evaluations.get(assignee, taskId);
        assertThat(evaluation.status()).isEqualTo(Status.PENDING);
        assertThat(evaluation.score()).isNull(); assertThat(evaluation.reason()).isNull();
        assertThat(evaluation.criteria()).isEmpty();
        approvals.approve(reviewer, evaluation.approvalId());
        assertThat(count("task_ai_evaluations")).isEqualTo(1);
        assertThat(count("outbox_events")).isEqualTo(1);
    }
    @Test @DisplayName("새 평가는 공통 설정을 사용하고 기존 예약의 모델·입력 한도는 설정 변경에도 유지한다")
    void usesGlobalPolicyAndKeepsReservedPolicy() {
        Long first = approvedTask();
        doReturn("changed-model").when(properties).model();
        doReturn(1024L).when(properties).maxInputBytes();
        Long second = approvedTask();
        assertThat(evaluations.get(assignee, first).model()).isEqualTo("test-model-v1");
        assertThat(evaluations.get(assignee, second).model()).isEqualTo("changed-model");
        var firstExecution = executions.claim();
        assertThat(firstExecution.taskId()).isEqualTo(first);
        assertThat(firstExecution.policy().model()).isEqualTo("test-model-v1");
        assertThat(firstExecution.policy().maxBytes()).isEqualTo(10485760L);
        assertThat(executions.complete(firstExecution, validator.validate(
                EvaluationResultValidatorTest.success(4), executions.loadInput(firstExecution)))).isTrue();
        var secondExecution = executions.claim();
        assertThat(secondExecution.taskId()).isEqualTo(second);
        assertThat(secondExecution.policy().model()).isEqualTo("changed-model");
        assertThat(secondExecution.policy().maxBytes()).isEqualTo(1024L);
    }
    @Test @DisplayName("승인 자료에 접근할 수 없으면 409 안내를 반환하고 승인·완료·평가 예약을 반영하지 않는다")
    void refusesApprovalWithoutAccessibleDeliverable() throws Exception {
        Long taskId = activeTask();
        var deliverable = deliverables.upload(assignee, teamId,
                new UploadDeliverableRequest(taskId, "결과", null, DeliverableCategory.OTHER),
                new MockMultipartFile("file", "result.txt", "text/plain", "original".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Long approvalId = request(taskId);
        String fileKey = jdbc.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, deliverable.id());
        files.delete(fileKey);

        mvc.perform(post("/api/approvals/" + approvalId + "/approve").with(as(reviewer)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EVALUATION_INPUT_INVALID"));

        assertThat(tasks.getTask(assignee, taskId).task().status()).isEqualTo(TaskStatus.PENDING_APPROVAL);
        assertThat(approvals.getHistory(reviewer, taskId)).singleElement()
                .satisfies(approval -> assertThat(approval.status().name()).isEqualTo("PENDING"));
        assertCode(() -> evaluations.get(assignee, taskId), "AI_EVALUATION_NOT_FOUND");
        assertThat(count("outbox_events")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM activity_logs WHERE action='TASK_COMPLETION_APPROVED'", Long.class)).isZero();
    }
    @Test @DisplayName("요청 시간 제한을 넘긴 평가 호출은 중단하고 동일 입력 재시도를 예약한다")
    void boundsCallTime() {
        Long taskId = approvedTask();
        when(client.evaluate(any(), anyString())).thenAnswer(call -> {
            new CountDownLatch(1).await(10, TimeUnit.SECONDS); return EvaluationResultValidatorTest.success(4);
        });
        long started = System.nanoTime();
        assertThat(worker.processOne(client)).isTrue();
        assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)).isLessThan(5);
        assertThat(evaluations.get(assignee, taskId).status()).isEqualTo(Status.PENDING);
        assertThat(jdbc.queryForObject("SELECT attempts FROM outbox_events", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT available_at FROM outbox_events", OffsetDateTime.class).toInstant()).isEqualTo(NOW.plusSeconds(60));
    }
    @Test @DisplayName("평가 예약 저장 실패는 DONE·승인 결정·아웃박스·감사를 모두 롤백한다")
    void rollsBackApprovalWhenReservationFails() {
        Long taskId = taskWithText();
        Long approvalId = request(taskId);
        jdbc.execute("CREATE FUNCTION fail_ai_insert() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test failure'; END $$");
        jdbc.execute("CREATE TRIGGER fail_ai BEFORE INSERT ON task_ai_evaluations FOR EACH ROW EXECUTE FUNCTION fail_ai_insert()");
        try {
            assertThatThrownBy(() -> approvals.approve(reviewer, approvalId)).isInstanceOf(RuntimeException.class);
            assertThat(tasks.getTask(assignee, taskId).task().status()).isEqualTo(TaskStatus.PENDING_APPROVAL);
            assertThat(jdbc.queryForObject("SELECT status FROM task_approvals WHERE id=?", String.class, approvalId)).isEqualTo("PENDING");
            assertThat(count("task_ai_evaluations")).isZero(); assertThat(count("outbox_events")).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM activity_logs WHERE action='TASK_COMPLETION_APPROVED'", Long.class)).isZero();
        } finally {
            jdbc.execute("DROP TRIGGER fail_ai ON task_ai_evaluations"); jdbc.execute("DROP FUNCTION fail_ai_insert()");
        }
    }
    @Test @DisplayName("아웃박스 저장 실패는 평가 예약·승인·DONE·감사를 함께 롤백한다")
    void rollsBackOutboxFailure() {
        Long taskId = taskWithText();
        Long approvalId = request(taskId);
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT reject_outbox CHECK (false)");
        try {
            assertThatThrownBy(() -> approvals.approve(reviewer, approvalId)).isInstanceOf(RuntimeException.class);
            assertThat(tasks.getTask(assignee, taskId).task().status()).isEqualTo(TaskStatus.PENDING_APPROVAL);
            assertThat(jdbc.queryForObject("SELECT status FROM task_approvals WHERE id=?", String.class, approvalId)).isEqualTo("PENDING");
            assertThat(count("task_ai_evaluations")).isZero();
            assertThat(count("outbox_events")).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM activity_logs WHERE action='TASK_COMPLETION_APPROVED'", Long.class)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT reject_outbox");
        }
    }

    @Test @DisplayName("HTTP 조회는 담당자·MANAGER·고정 승인자만 허용하고 작업 없음과 평가 없음을 구분한다")
    void validatesHttpAccessAndExactDto() throws Exception {
        Long taskId = approvedTask();
        for (UUID allowed : List.of(assignee, manager, reviewer)) {
            var response = mvc.perform(get("/api/tasks/" + taskId + "/ai-evaluation").with(as(allowed)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
                    .andExpect(jsonPath("$.score").isEmpty()).andExpect(jsonPath("$.criteria").isArray())
                    .andExpect(jsonPath("$.model").value("test-model-v1")).andReturn();
            var responseBody = mapper.readTree(response.getResponse().getContentAsString());
            assertThat(responseBody.properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                    "id", "taskId", "approvalId", "status", "score", "criteria", "reason", "unverified",
                    "failureCode", "model", "createdAt", "updatedAt");
        }
        for (UUID denied : List.of(leader, ordinary, pending, outsider)) {
            mvc.perform(get("/api/tasks/" + taskId + "/ai-evaluation").with(as(denied)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        mvc.perform(get("/api/tasks/" + taskId + "/ai-evaluation")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/tasks/99999999/ai-evaluation").with(as(assignee)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        Long unapproved = activeTask();
        mvc.perform(get("/api/tasks/" + unapproved + "/ai-evaluation").with(as(assignee)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("AI_EVALUATION_NOT_FOUND"));
        mvc.perform(get("/api/tasks/0/ai-evaluation").with(as(assignee))).andExpect(status().isBadRequest());
        verifyNoInteractions(client);
        assertThat(count("task_ai_evaluations")).isEqualTo(1);
    }
    @Test @DisplayName("담당자 또는 고정 승인자가 탈퇴하면 조회 권한을 잃는다")
    void rejectsFormerMembers() {
        Long taskId = approvedTask();
        members.deleteAll(members.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED).stream()
                .filter(member -> member.getUserId().equals(reviewer)).toList());
        assertCode(() -> evaluations.get(reviewer, taskId), "FORBIDDEN");
    }
    @Test @DisplayName("워커는 외부 호출 중 트랜잭션을 열지 않으며 0점 성공도 불변으로 저장한다")
    void completesOutsideTransactionAndDoesNotRepeat() throws Exception {
        Long taskId = approvedTask();
        when(client.evaluate(any(), anyString())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            EvaluationInput input = call.getArgument(0);
            assertThat(input.title()).isEqualTo("설문 분석"); assertThat(input.sources()).hasSize(1);
            assertThat(input.sources().get(0).text()).isEqualTo("결과 내용");
            assertThat(evaluations.get(assignee, taskId).status()).isEqualTo(Status.PROCESSING);
            var result = mapper.readTree(EvaluationResultValidatorTest.success(0));
            var evidence = mapper.createObjectNode().put("deliverableId", input.sources().get(0).id())
                    .put("sourceType", "TEXT").put("kind", "TEXT_QUOTE").put("quote", "결과 내용");
            evidence.putNull("observation").putNull("location");
            ((ArrayNode) result.path("criteria").get(0).path("evidence")).add(evidence);
            return result.toString();
        });
        assertThat(worker.processOne(client)).isTrue();
        assertThat(evaluations.get(assignee, taskId).score()).isEqualByComparingTo("0");
        assertThat(evaluations.get(assignee, taskId).status()).isEqualTo(Status.COMPLETED);
        mvc.perform(get("/api/tasks/{id}/ai-evaluation", taskId).with(as(assignee)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.score").value(0))
                .andExpect(jsonPath("$.criteria[0].evidence[0].quote").value("결과 내용"))
                .andExpect(jsonPath("$.criteria[0].evidence[0].sourceType").value("TEXT"));
        assertThat(worker.processOne(client)).isFalse();
        verify(client, times(1)).evaluate(any(), anyString());
    }
    @Test @DisplayName("자동 기술 재시도는 동일 입력·모델로 1분·5분 뒤 최대 세 번만 실행한다")
    void limitsRetriesAndPinsInputs() {
        Long taskId = approvedTask();
        when(client.evaluate(any(), anyString())).thenThrow(new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE));
        assertThat(worker.processOne(client)).isTrue();
        assertThat(worker.processOne(client)).isFalse();
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        assertThat(worker.processOne(client)).isTrue();
        when(clock.instant()).thenReturn(NOW.plusSeconds(359));
        assertThat(worker.processOne(client)).isFalse();
        when(clock.instant()).thenReturn(NOW.plusSeconds(360));
        assertThat(worker.processOne(client)).isTrue();
        assertThat(evaluations.get(assignee, taskId).status()).isEqualTo(Status.NEEDS_REVIEW);
        assertThat(evaluations.get(assignee, taskId).score()).isNull();
        assertThat(evaluations.get(assignee, taskId).failureCode()).isEqualTo(FailureCode.UPSTREAM_UNAVAILABLE);
        assertThat(jdbc.queryForObject("SELECT attempts FROM outbox_events", Integer.class)).isEqualTo(3);
        assertThat(worker.processOne(client)).isFalse();
        var captured = org.mockito.ArgumentCaptor.forClass(EvaluationInput.class);
        verify(client, times(3)).evaluate(captured.capture(), eq("test-model-v1"));
        assertThat(captured.getAllValues().stream().map(input -> List.of(input.title(), input.description(), input.sources())).distinct()).hasSize(1);
    }
    @Test @DisplayName("제공자의 영구 거절은 첫 실패에 평가 불가로 종료하고 운영자 확인을 안내한다")
    void finishesPermanentProviderFailureWithoutRetry() throws Exception {
        Long taskId = approvedTask();
        when(client.evaluate(any(), anyString())).thenThrow(new EvaluationFailure(FailureCode.PROVIDER_REQUEST_REJECTED));

        assertThat(worker.processOne(client)).isTrue();

        var result = evaluations.get(assignee, taskId);
        assertThat(result.status()).isEqualTo(Status.NEEDS_REVIEW);
        assertThat(result.score()).isNull();
        assertThat(result.failureCode()).isEqualTo(FailureCode.PROVIDER_REQUEST_REJECTED);
        assertThat(result.reason()).contains("서비스 운영자").doesNotContain("잠시 후 재시도");
        mvc.perform(get("/api/tasks/{id}/ai-evaluation", taskId).with(as(assignee)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_REVIEW"))
                .andExpect(jsonPath("$.failureCode").value("PROVIDER_REQUEST_REJECTED"));
        when(clock.instant()).thenReturn(NOW.plusSeconds(360));
        assertThat(worker.processOne(client)).isFalse();
        verify(client, times(1)).evaluate(any(), anyString());
    }
    @Test @DisplayName("출력 검증 실패는 재시도하고 자료 읽기 불가는 재시도 없이 null 점수로 종료한다")
    void distinguishesTechnicalAndMaterialFailures() {
        Long taskId = approvedTask();
        when(client.evaluate(any(), anyString())).thenReturn("bad json");
        worker.processOne(client);
        assertThat(evaluations.get(assignee, taskId).status()).isEqualTo(Status.PENDING);
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        when(client.evaluate(any(), anyString())).thenReturn("""
                {"status":"NEEDS_REVIEW","criteria":[],"reason":"원본을 읽지 못했습니다",
                "unverified":[],"failureCode":"DOCUMENT_UNREADABLE"}
                """);
        worker.processOne(client);
        assertThat(evaluations.get(assignee, taskId).failureCode()).isEqualTo(FailureCode.DOCUMENT_UNREADABLE);
        assertThat(evaluations.get(assignee, taskId).score()).isNull();
        assertThat(worker.processOne(client)).isFalse();
    }
    @Test @DisplayName("만료된 실행 응답은 새 실행 및 성공 결과를 덮어쓰지 못한다")
    void fencesExpiredResponses() {
        Long taskId = approvedTask();
        var old = executions.claim(); var input = executions.loadInput(old);
        when(clock.instant()).thenReturn(NOW.plusSeconds(61)); executions.recoverExpired();
        var result = validator.validate(EvaluationResultValidatorTest.success(4), input);
        assertThat(executions.complete(old, result)).isFalse();
        when(clock.instant()).thenReturn(NOW.plusSeconds(121));
        var fresh = executions.claim(); assertThat(fresh.token()).isNotEqualTo(old.token());
        assertThat(executions.complete(fresh, result)).isTrue();
        assertThat(executions.fail(old, new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE))).isFalse();
        assertThat(evaluations.get(assignee, taskId).score()).isEqualByComparingTo("100");
    }
    @Test @DisplayName("동시 워커는 한 승인 실행을 한 번만 가져간다")
    void claimsOnlyOnceConcurrently() throws Exception {
        approvedTask();
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> { start.await(); return executions.claim(); });
            var second = executor.submit(() -> { start.await(); return executions.claim(); });
            start.countDown();
            var results = java.util.Arrays.asList(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
            assertThat(results.stream().filter(java.util.Objects::nonNull)).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT attempts FROM outbox_events", Integer.class)).isEqualTo(1);
        } finally { executor.shutdownNow(); }
    }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    @DisplayName("처리 중 기한이 만료된 성공·실패 응답은 평가 상태와 결과를 변경하지 않는다")
    void ignoresExpiredExecutionResponse(boolean successfulResponse) throws Exception {
        Long taskId = approvedTask();
        var execution = executions.claim();
        var result = validator.validate(EvaluationResultValidatorTest.success(4), executions.loadInput(execution));
        Instant expiredAt = NOW.plus(properties.leaseDuration()).plusSeconds(1);
        var responseExecutor = Executors.newSingleThreadExecutor();
        var pendingResponse = new AtomicReference<Future<Boolean>>();
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
                lifecycleGuard.lifecycle(teamId);
                pendingResponse.set(responseExecutor.submit(() -> successfulResponse
                        ? executions.complete(execution, result)
                        : executions.fail(execution, new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE))));
                try { awaitBlockedExecution(); }
                catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
                when(clock.instant()).thenReturn(expiredAt);
            });

            assertThat(pendingResponse.get().get(5, TimeUnit.SECONDS)).isFalse();
            assertThat(evaluations.get(assignee, taskId).status()).isEqualTo(Status.PROCESSING);
            assertThat(evaluations.get(assignee, taskId).score()).isNull();
            executions.recoverExpired();
            assertThat(evaluations.get(assignee, taskId).status()).isEqualTo(Status.PENDING);
        } finally { responseExecutor.shutdownNow(); }
    }

    private void awaitBlockedExecution() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM pg_locks WHERE locktype='advisory' AND NOT granted
                    AND database=(SELECT oid FROM pg_database WHERE datname=current_database()))
                """, Boolean.class))) {
            if (System.nanoTime() >= deadline) throw new IllegalStateException("평가 응답의 대기 상태를 준비하지 못했습니다.");
            Thread.sleep(10);
        }
    }
    @Test @DisplayName("저장된 크기와 실제 파일 크기가 다르면 AI 호출 없이 읽기 불가로 종료한다")
    void rejectsFileSizeMismatch() {
        Long taskId = activeTask();
        var deliverable = deliverables.upload(assignee, teamId,
                new UploadDeliverableRequest(taskId, "결과", null, DeliverableCategory.OTHER),
                new MockMultipartFile("file", "result.txt", "text/plain", "original".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        approvals.approve(reviewer, request(taskId));
        String fileKey = jdbc.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, deliverable.id());
        files.delete(fileKey);
        files.write(fileKey, "modified-file".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        worker.processOne(client);

        assertThat(evaluations.get(assignee, taskId).failureCode()).isEqualTo(FailureCode.DOCUMENT_UNREADABLE);
        assertThat(evaluations.get(assignee, taskId).score()).isNull();
        verifyNoInteractions(client);
    }
    @Test @DisplayName("완료 안내와 요청은 자료 없음·미지원 원본·입력 한도 오류를 같은 코드로 반환한다")
    void checksCompletionMaterials() {
        Long empty = activeTask();
        assertThat(tasks.getTask(assignee, empty).task().completionBlockReason().name()).isEqualTo("EVALUATION_DELIVERABLE_REQUIRED");
        assertCode(() -> request(empty), "EVALUATION_DELIVERABLE_REQUIRED");
        byte[] ole = {(byte)0xd0,(byte)0xcf,0x11,(byte)0xe0,(byte)0xa1,(byte)0xb1,0x1a,(byte)0xe1};
        deliverables.upload(assignee, teamId, new UploadDeliverableRequest(empty, "발표 자료", null, DeliverableCategory.OTHER),
                new MockMultipartFile("file", "report.ppt", "application/octet-stream", ole));
        assertThat(tasks.getTask(assignee, empty).task().completionBlockReason().name()).isEqualTo("EVALUATION_INPUT_INVALID");
        assertCode(() -> request(empty), "EVALUATION_INPUT_INVALID");
        Long many = activeTask();
        for (int i = 0; i < 11; i++) text(many);
        assertThat(tasks.getTask(assignee, many).task().completionBlockReason().name()).isEqualTo("EVALUATION_INPUT_LIMIT_EXCEEDED");
        assertCode(() -> request(many), "EVALUATION_INPUT_LIMIT_EXCEEDED");
        assertThat(count("task_approvals")).isZero();
    }
    @ParameterizedTest @ValueSource(strings = {"txt", "doc", "docx"})
    @DisplayName("지원 파일은 추출 없이 저장한 원본 바이트를 그대로 전달한다")
    void passesOriginalFileBytes(String extension) {
        Long taskId = activeTask();
        byte[] original = switch (extension) {
            case "doc" -> new byte[]{(byte)0xd0,(byte)0xcf,0x11,(byte)0xe0,(byte)0xa1,(byte)0xb1,0x1a,(byte)0xe1,1};
            case "docx" -> new byte[]{'P','K',3,4,1};
            default -> "설문 결과 원본\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        };
        deliverables.upload(assignee, teamId, new UploadDeliverableRequest(taskId, "결과", null, DeliverableCategory.OTHER),
                new MockMultipartFile("file", "실명-보고서." + extension, "application/octet-stream", original));
        approvals.approve(reviewer, request(taskId));
        when(client.evaluate(any(), anyString())).thenAnswer(call -> {
            EvaluationInput input = call.getArgument(0);
            assertThat(input.sources().get(0).originalBytes()).containsExactly(original);
            assertThat(input.sources().get(0).filename()).doesNotContain("실명");
            return EvaluationResultValidatorTest.success(3);
        });
        worker.processOne(client);
        assertThat(evaluations.get(assignee, taskId).score()).isEqualByComparingTo("75");
    }
    @Test @DisplayName("팀 삭제 요청 중 새 평가를 시작하지 않으며 팀 삭제 시 평가·예약도 제거한다")
    void pausesAndCascadesDeletion() {
        Long taskId = approvedTask();
        jdbc.update("""
                INSERT INTO team_deletion_requests(team_id,requested_by,target_membership_version,requested_at,scope_hash,task_count,deliverable_count)
                SELECT id,leader_id,membership_version,now(),repeat('a',64),1,1 FROM teams WHERE id=?
                """, teamId);
        assertThat(executions.claim()).isNull();
        jdbc.update("DELETE FROM team_deletion_requests WHERE team_id=?", teamId);
        assertThat(executions.claim()).isNotNull();
        jdbc.update("DELETE FROM deliverables WHERE team_id=?", teamId);
        jdbc.update("DELETE FROM teams WHERE id=?", teamId);
        for (String table : List.of("task_ai_evaluations", "outbox_events")) assertThat(count(table)).isZero();
    }
    private UUID user(String name) { return auth.login(new GoogleIdentity(name, name + "@example.com", name)).id(); }
    private OffsetDateTime at(String value) { return OffsetDateTime.parse(value); }
    private Long activeTask() {
        TaskResponse task = tasks.createTask(assignee, teamId, new CreateTaskRequest("설문 분석", "집계와 개선안을 정리합니다", 3,
                at("2026-10-10T00:00:00Z"), List.of(new TaskAssigneeRequest(assignee, 100)), reviewer));
        return tasks.updateTask(assignee, task.id(), new UpdateTaskRequest(0L, null, null, null, null, TaskStatus.IN_PROGRESS, null, null)).id();
    }
    private void text(Long taskId) {
        deliverables.create(assignee, teamId, new CreateDeliverableRequest(taskId, "결과", null,
                DeliverableCategory.OTHER, DeliverableType.TEXT, "결과 내용"));
    }
    private Long taskWithText() { Long taskId = activeTask(); text(taskId); return taskId; }
    private Long request(Long taskId) { return approvals.requestCompletion(assignee, taskId, tasks.getTask(assignee, taskId).task().version()).id(); }
    private Long approvedTask() { Long taskId = taskWithText(); approvals.approve(reviewer, request(taskId)); return taskId; }
    private long count(String table) { return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class); }
    private void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOf(ApiException.class)
                .satisfies(failure -> assertThat(((ApiException) failure).getCode()).isEqualTo(code));
    }
    private RequestPostProcessor as(UUID userId) {
        return authentication(new UsernamePasswordAuthenticationToken(userId.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
}
