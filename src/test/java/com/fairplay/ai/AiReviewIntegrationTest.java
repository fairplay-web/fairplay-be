package com.fairplay.ai;

import com.fairplay.ai.client.OpenAiReviewClient;
import com.fairplay.ai.client.ReviewFailure;
import com.fairplay.ai.client.ReviewInput;
import com.fairplay.ai.config.AiReviewProperties;
import com.fairplay.ai.dto.AiReviewResponse.*;
import com.fairplay.ai.dto.AiReviewResponse;
import com.fairplay.ai.service.AiReviewService;
import com.fairplay.ai.service.AiReviewWorker;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.*;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.deliverable.service.DeliverableQueryService;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.UpdateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundLifecycleWorker;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.*;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamService;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.ai-review.enabled=true", "app.ai-review.openai-api-key=test-key", "app.ai-review.poll-delay=3600000",
        "app.ai-review.supported-extensions=txt,md,pdf,doc,docx,ppt,pptx,xls,xlsx"})
@AutoConfigureMockMvc
class AiReviewIntegrationTest extends PostgresIntegrationTest {
    private static final Instant START = Instant.parse("2026-10-03T12:00:00Z");
    private static final Path ROOT = temporaryRoot();
    @DynamicPropertySource static void storage(DynamicPropertyRegistry registry) { registry.add("app.deliverables.storage-root", () -> ROOT.toString()); }
    @LocalServerPort int port;
    @Autowired AiReviewService aiReviewService;
    @Autowired AiReviewWorker aiReviewWorker;
    @Autowired AiReviewProperties aiReviewProperties;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired DeliverableQueryService deliverableQueryService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired LocalFileStore localFileStore;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired EvaluationRoundLifecycleWorker evaluationRoundLifecycleWorker;
    @Autowired JsonMapper jsonMapper;
    @Autowired MockMvc mockMvc;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @MockitoBean OpenAiReviewClient openAiReviewClient;
    @MockitoBean GoogleOAuthClient googleOAuthClient;
    @MockitoBean Clock clock;
    private final AtomicReference<Instant> time = new AtomicReference<>(START);
    private UUID manager, leader, member, otherMember, colleague, pending, outsider;
    private Long teamId, spaceId;

    @BeforeEach
    void prepare() {
        time.set(START);
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        when(clock.instant()).thenAnswer(ignored -> time.get());
        aiReviewProperties.setEnabled(true);
        aiReviewProperties.setMaxDeliverables(10);
        aiReviewProperties.setMaxInputBytes(10485760);
        aiReviewProperties.setSupportedExtensions(java.util.Set.of("txt", "md", "pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx"));
        manager = user("manager"); leader = user("leader"); member = user("member"); otherMember = user("otherMember");
        colleague = user("colleague"); pending = user("pending"); outsider = user("outsider");
        var space = spaceService.createSpace(manager, "프로젝트", null, at("2026-11-01T09:00:00"), at("2026-12-01T09:00:00"));
        spaceId = space.getId();
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), at("2026-10-02T09:00:00"), at("2026-10-04T09:00:00"), 0L);
        for (UUID userId : List.of(leader, member, otherMember, colleague, pending)) spaceMembershipRepository.save(new SpaceMembership(space.getId(), userId, SpaceMemberRole.USER));
        teamId = teamService.createTeam(leader, space.getId(), "팀").id();
        for (UUID userId : List.of(member, otherMember, colleague)) teamMembershipRepository.save(new TeamMembership(teamId, space.getId(), userId, TeamMembershipStatus.APPROVED));
        teamMembershipRepository.save(new TeamMembership(teamId, space.getId(), pending, TeamMembershipStatus.PENDING));
        when(openAiReviewClient.review(any(), any())).thenAnswer(call -> completed(call.getArgument(0)));
    }

    @Test @DisplayName("실제 HTTP 세션·CSRF로 추가 본문·쿼리를 무시하고 경로 작업의 검토를 접수·조회한다")
    void sessionAndCsrfFlow() throws Exception {
        TaskResponse task = task();
        text(task.id(), "제출 자료");
        when(googleOAuthClient.authenticate("member-code")).thenReturn(new GoogleIdentity("member", "member@example.com", "member"));
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient browser = HttpClient.newBuilder().cookieHandler(cookies).build();
        var csrfResponse = browser.send(HttpRequest.newBuilder(uri("/api/auth/csrf")).GET().build(), HttpResponse.BodyHandlers.ofString());
        String token = jsonMapper.readTree(csrfResponse.body()).get("token").asText();
        var login = browser.send(HttpRequest.newBuilder(uri("/api/auth/google")).header("X-CSRF-TOKEN", token)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"code\":\"member-code\"}")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).isEqualTo(200);
        token = jsonMapper.readTree(browser.send(HttpRequest.newBuilder(uri("/api/auth/csrf")).GET().build(), HttpResponse.BodyHandlers.ofString()).body()).get("token").asText();
        String path = path(task.id());
        assertThat(browser.send(HttpRequest.newBuilder(uri(path)).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        var accepted = browser.send(HttpRequest.newBuilder(uri(path + "?taskId=99999999&model=ignored"))
                .header("X-CSRF-TOKEN", token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"taskId\":99999999,\"title\":\"무시할 제목\",\"deliverableIds\":[99999999]}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(accepted.statusCode()).isEqualTo(202);
        JsonNode response = jsonMapper.readTree(accepted.body());
        assertThat(response.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder("id", "taskId", "status", "isCurrent",
                "summary", "strengths", "findings", "limitations", "reviewedSources", "completedAt", "failureCode", "failureDeliverableId", "createdAt", "updatedAt");
        assertThat(response.get("status").asText()).isEqualTo("PENDING");
        assertThat(response.get("taskId").asLong()).isEqualTo(task.id());
        assertThat(response.get("summary").isNull()).isTrue();
        assertThat(response.get("strengths")).isEmpty();
        assertThat(browser.send(HttpRequest.newBuilder(uri(path + "?reviewId=99999999&expectedVersion=invalid"))
                .header("Content-Type", "application/json").method("GET", HttpRequest.BodyPublishers.ofString("ignored payload"))
                .build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        aiReviewWorker.processOne();
        var finished = jsonMapper.readTree(browser.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString()).body());
        assertThat(finished.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(finished.get("failureDeliverableId").isNull()).isTrue();
        assertThat(cookies.getCookieStore().getCookies()).anyMatch(cookie -> cookie.getName().equals("FAIRPLAY_SESSION"));
    }

    @Test @DisplayName("실행은 담당자만, 조회는 현재 담당자만 허용하고 없는 작업과 미실행을 구분한다")
    void permissionsAndErrors() throws Exception {
        TaskResponse task = task();
        text(task.id(), "자료");
        mockMvc.perform(get(path(task.id()))).andExpect(status().isUnauthorized());
        mockMvc.perform(post(path(task.id())).with(as(member))).andExpect(status().isForbidden());
        mockMvc.perform(get(path(99999999L)).with(as(member))).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        mockMvc.perform(get(path(task.id())).with(as(member))).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("AI_REVIEW_NOT_FOUND"));
        for (UUID actor : List.of(leader, otherMember, manager, pending, outsider)) {
            mockMvc.perform(post(path(task.id()) + "?userId=" + member).with(as(actor)).with(csrf().asHeader())
                    .content("{\"userId\":\"" + member + "\"}")).andExpect(status().isForbidden());
        }
        aiReviewService.request(member, task.id());
        mockMvc.perform(get(path(task.id())).with(as(member))).andExpect(status().isOk());
        for (UUID actor : List.of(leader, otherMember, manager, colleague, pending, outsider))
            mockMvc.perform(get(path(task.id()) + "?userId=" + member).with(as(actor)))
                    .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/tasks/0/ai-review").with(as(member))).andExpect(status().isBadRequest());
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?", teamId, member);
        mockMvc.perform(get(path(task.id())).with(as(member))).andExpect(status().isForbidden());
    }

    @Test @DisplayName("동일 입력의 진행·성공 결과는 재사용하고 실제 입력 변경만 무효화한다")
    void reuseAndInputChanges() throws Exception {
        TaskResponse task = task();
        var material = text(task.id(), "원문");
        var submitted = aiReviewService.request(member, task.id());
        assertThat(aiReviewService.request(member, task.id()).created()).isFalse();
        aiReviewWorker.processOne();
        assertThat(aiReviewService.request(member, task.id()).response().id()).isEqualTo(submitted.response().id());
        var same = jsonMapper.readValue("{\"expectedVersion\":0,\"title\":\"메타데이터 변경\"}", UpdateDeliverableRequest.class);
        deliverableCommandService.update(member, material.id(), same, null);
        taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(current(task.id()).version(), null, null, 150,
                at("2026-10-08T09:00:00"), null, null, null, null));
        taskCommandService.updateContribution(member, task.id(), contribution(current(task.id()).version()));
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isTrue();
        deliverableCommandService.update(member, material.id(), jsonMapper.readValue("{\"expectedVersion\":1,\"text\":\"원문\"}", UpdateDeliverableRequest.class), null);
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isTrue();
        taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(current(task.id()).version(), "변경 제목", null, null, null, null, null, null, null));
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isFalse();
        taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(current(task.id()).version(), task.title(), null, null, null, null, null, null, null));
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isFalse();
        mockMvc.perform(post(path(task.id())).with(as(member)).with(csrf().asHeader()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"));
        assertThat(aiReviewService.get(member, task.id()).id()).isNotEqualTo(submitted.response().id());
    }

    @Test @DisplayName("완료 시각과 검토 당시 자료 정보는 자료명 변경·본문 수정·삭제 후에도 유지된다")
    void preservesReviewedSourcesAndCompletionTime() throws Exception {
        var task = task();
        var material = text(task.id(), "검토 원문");
        var file = deliverableCommandService.createFileDeliverable(member, teamId, new UploadDeliverableRequest(task.id(), "검토 파일", null), file("원본 파일"));
        var accepted = aiReviewService.request(member, task.id()).response();
        assertThat(accepted.completedAt()).isNull();
        assertThat(accepted.reviewedSources()).isEmpty();
        time.set(START.plusSeconds(5));
        aiReviewWorker.processOne();
        var completed = aiReviewService.get(member, task.id());
        var completedAt = at("2026-10-03T21:00:05");
        var sources = List.of(new ReviewedSource(material.id(), "결과", DeliverableType.TEXT, 0L),
                new ReviewedSource(file.id(), "검토 파일", DeliverableType.FILE, 0L));
        assertThat(completed.completedAt()).isEqualTo(completedAt);
        assertThat(completed.reviewedSources()).containsExactlyElementsOf(sources);
        time.set(START.plusSeconds(10));
        deliverableCommandService.update(member, material.id(), update("{\"expectedVersion\":0,\"title\":\"바뀐 자료명\"}"), null);
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isTrue();
        deliverableCommandService.update(member, material.id(), update("{\"expectedVersion\":1,\"text\":\"보완 원문\"}"), null);
        deliverableCommandService.delete(member, file.id(), 0L);
        var past = aiReviewService.get(member, task.id());
        assertThat(past.isCurrent()).isFalse();
        assertThat(past.updatedAt()).isEqualTo(at("2026-10-03T21:00:10"));
        assertThat(past.completedAt()).isEqualTo(completedAt);
        assertThat(past.reviewedSources()).containsExactlyElementsOf(sources);
        time.set(START.plusSeconds(60));
        assertThat(aiReviewService.request(member, task.id()).created()).isTrue();
        aiReviewWorker.processOne();
        var fresh = aiReviewService.get(member, task.id());
        assertThat(fresh.completedAt()).isEqualTo(at("2026-10-03T21:01:00"));
        assertThat(fresh.reviewedSources()).containsExactly(new ReviewedSource(material.id(), "바뀐 자료명", DeliverableType.TEXT, 2L));
    }

    @Test @DisplayName("담당자들의 동시 새 요청은 하나만 접수하며 같은 진행 상태를 공유한다")
    void concurrentRequests() throws Exception {
        var task = taskCommandService.createTask(member, teamId, new CreateTaskRequest("공동 작업", "결과 작성", 30, (at("2026-10-10T09:00:00")).minusDays(1), at("2026-10-10T09:00:00"),
                List.of(new TaskAssigneeRequest(member, 50), new TaskAssigneeRequest(colleague, 50))));
        text(task.id(), "자료");
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> { start.await(); return aiReviewService.request(member, task.id()); });
            var second = executor.submit(() -> { start.await(); return aiReviewService.request(colleague, task.id()); });
            start.countDown();
            var a = first.get(10, TimeUnit.SECONDS); var b = second.get(10, TimeUnit.SECONDS);
            assertThat(List.of(a.created(), b.created())).containsExactlyInAnyOrder(true, false);
            assertThat(a.response().id()).isEqualTo(b.response().id());
        } finally { executor.shutdownNow(); }
    }

    @Test @DisplayName("자료가 바뀐 진행 중 실행은 재접수를 막고 호출 중 수정은 과거 피드백으로 표시한다")
    void editableDuringCall() throws Exception {
        TaskResponse task = task();
        var material = text(task.id(), "원문");
        aiReviewService.request(member, task.id());
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); release.await(10, TimeUnit.SECONDS); return completed(call.getArgument(0)); }).when(openAiReviewClient).review(any(), any());
        var executor = Executors.newSingleThreadExecutor();
        try {
            var running = executor.submit(aiReviewWorker::processOne);
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            deliverableCommandService.update(member, material.id(), jsonMapper.readValue("{\"expectedVersion\":0,\"title\":\"수정된 자료명\",\"text\":\"보완 원문\"}", UpdateDeliverableRequest.class), null);
            assertCode(() -> aiReviewService.request(member, task.id()), "AI_REVIEW_IN_PROGRESS");
            release.countDown(); running.get(10, TimeUnit.SECONDS);
            var result = aiReviewService.get(member, task.id());
            assertThat(result.status()).isEqualTo(Status.COMPLETED);
            assertThat(result.isCurrent()).isFalse();
            assertThat(result.reviewedSources()).containsExactly(new ReviewedSource(material.id(), "결과", DeliverableType.TEXT, 0L));
            assertThat(result.completedAt()).isNotNull();
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test @DisplayName("AI 처리 중에도 작업 완료은 가능하고 새 검토 실행은 잠긴다")
    void completionIsIndependent() throws Exception {
        TaskResponse task = task(); text(task.id(), "완료 자료");
        taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(current(task.id()).version(), null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        aiReviewService.request(member, task.id());
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); release.await(10, TimeUnit.SECONDS); return completed(call.getArgument(0)); }).when(openAiReviewClient).review(any(), any());
        var executor = Executors.newSingleThreadExecutor();
        try {
            var running = executor.submit(aiReviewWorker::processOne);
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            completeTask(task.id());
            assertCode(() -> aiReviewService.request(member, task.id()), "TASK_LOCKED");
            assertThat(current(task.id()).status()).isEqualTo(TaskStatus.DONE);
            release.countDown(); running.get(10, TimeUnit.SECONDS);
            assertThat(aiReviewService.get(member, task.id()).status()).isEqualTo(Status.COMPLETED);
            aiReviewProperties.setEnabled(false);
            assertThat(aiReviewService.get(member, task.id()).status()).isEqualTo(Status.COMPLETED);
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test @DisplayName("전체 기한 만료는 실패로 종료하고 이전 실행의 늦은 결과는 새 실행을 덮어쓰지 않는다")
    void expiresAndRejectsLateResult() throws Exception {
        TaskResponse task = task(); text(task.id(), "원문");
        var initial = aiReviewService.request(member, task.id());
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); release.await(10, TimeUnit.SECONDS); return completed(call.getArgument(0)); }).when(openAiReviewClient).review(any(), any());
        var executor = Executors.newSingleThreadExecutor();
        try {
            var running = executor.submit(aiReviewWorker::processOne);
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            time.set(START.plusSeconds(180));
            assertThat(aiReviewService.get(member, task.id()).failureCode()).isEqualTo(FailureCode.REVIEW_TIMEOUT);
            var next = aiReviewService.request(member, task.id());
            assertThat(next.response().id()).isNotEqualTo(initial.response().id());
            release.countDown(); running.get(10, TimeUnit.SECONDS);
            var result = aiReviewService.get(member, task.id());
            assertThat(result.id()).isEqualTo(next.response().id());
            assertThat(result.status()).isEqualTo(Status.PENDING);
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test @DisplayName("파일 읽기 실패의 대상과 빈 값을 안내하고 새 검토를 바로 접수한다")
    void unreadableSourceAndRetry() throws Exception {
        TaskResponse task = task();
        var uploaded = deliverableCommandService.createFileDeliverable(member, teamId, new UploadDeliverableRequest(task.id(), "파일", null), file("자료"));
        String key = jdbcTemplate.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, uploaded.id());
        localFileStore.delete(key);
        aiReviewService.request(member, task.id());
        aiReviewWorker.processOne();
        var result = aiReviewService.get(member, task.id());
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.failureCode()).isEqualTo(FailureCode.DOCUMENT_UNREADABLE);
        assertThat(result.failureDeliverableId()).isEqualTo(uploaded.id());
        assertThat(result.completedAt()).isNull(); assertThat(result.reviewedSources()).isEmpty();
        assertThat(result.summary()).isNull(); assertThat(result.strengths()).isEmpty(); assertThat(result.findings()).isEmpty(); assertThat(result.limitations()).isEmpty();
        mockMvc.perform(post(path(task.id())).with(as(member)).with(csrf().asHeader()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test @DisplayName("접수 전 입력 검사는 연결 자료 전체의 개수·용량·활성 형식을 확인한다")
    void validatesInputAndFreezes() {
        TaskResponse task = task();
        assertCode(() -> aiReviewService.request(member, task.id()), "AI_REVIEW_INPUT_REQUIRED");
        deliverableCommandService.createTextDeliverable(member, teamId, new CreateDeliverableRequest(null, "공용", null, "연결 안 됨"));
        assertCode(() -> aiReviewService.request(member, task.id()), "AI_REVIEW_INPUT_REQUIRED");
        var material = text(task.id(), "1234567890");
        aiReviewProperties.setMaxInputBytes(9);
        assertCode(() -> aiReviewService.request(member, task.id()), "AI_REVIEW_INPUT_TOO_LARGE");
        aiReviewProperties.setMaxInputBytes(10);
        assertThat(aiReviewService.request(member, task.id()).created()).isTrue();
        aiReviewWorker.processOne();
        text(task.id(), "추가");
        aiReviewProperties.setMaxInputBytes(10485760);
        aiReviewProperties.setMaxDeliverables(1);
        time.set(START.plusSeconds(60));
        assertCode(() -> aiReviewService.request(member, task.id()), "AI_REVIEW_INPUT_TOO_LARGE");
        aiReviewProperties.setMaxDeliverables(10);
        deliverableCommandService.createFileDeliverable(member, teamId, new UploadDeliverableRequest(task.id(), "파일", null), file("원본"));
        aiReviewProperties.setSupportedExtensions(java.util.Set.of());
        assertCode(() -> aiReviewService.request(member, task.id()), "UNSUPPORTED_REVIEW_FORMAT");
        aiReviewProperties.setEnabled(false);
        assertCode(() -> aiReviewService.request(member, task.id()), "AI_REVIEW_UNAVAILABLE");
        aiReviewProperties.setEnabled(true);
        var freeze = teamDeletionService.createDeletionRequest(leader, teamId).response();
        assertCode(() -> aiReviewService.request(member, task.id()), "TEAM_DELETION_IN_PROGRESS");
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isFalse();
        teamDeletionService.updateDeletionConsent(member, freeze.id(), false);
        jdbcTemplate.update("UPDATE team_memberships SET status='REJECTED' WHERE team_id=? AND user_id<>?", teamId, member);
        assertCode(() -> aiReviewService.request(member, task.id()), "INSUFFICIENT_TEAM_MEMBERS");
    }

    @Test @DisplayName("호출 전 자료 또는 실행 조건 변경은 유료 호출 없이 실패로 종료한다")
    void stopsBeforeCall() {
        TaskResponse task = task(); text(task.id(), "자료");
        aiReviewService.request(member, task.id());
        taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(current(task.id()).version(), null, "설명 변경", null, null, null, null, null, null));
        aiReviewWorker.processOne();
        assertThat(aiReviewService.get(member, task.id()).failureCode()).isEqualTo(FailureCode.REVIEW_INPUT_CHANGED);
        time.set(START.plusSeconds(60));
        aiReviewService.request(member, task.id());
        taskCommandService.updateTask(member, task.id(), new UpdateTaskRequest(current(task.id()).version(), null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        completeTask(task.id());
        aiReviewWorker.processOne();
        assertThat(aiReviewService.get(member, task.id()).failureCode()).isEqualTo(FailureCode.REVIEW_NOT_EXECUTABLE);
    }

    @Test @DisplayName("FINAL 마감 직전 검토는 허용하고 정각·이후 POST는 기존 결과와 작업을 변경하지 않는다")
    void blocksRequestsAtFinalDeadlineAndKeepsStoredFeedbackReadable() throws Exception {
        TaskResponse reviewedTask = task();
        text(reviewedTask.id(), "완료한 검토 자료");
        TaskResponse unreviewedTask = task();
        text(unreviewedTask.id(), "아직 검토하지 않은 자료");
        EvaluationRoundResponse finalRound = openFinalRound();
        time.set(finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)).minusSeconds(1));

        mockMvc.perform(post(path(reviewedTask.id())).with(as(member)).with(csrf().asHeader()))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("PENDING"));
        aiReviewWorker.processOne();
        AiReviewResponse completedReview = aiReviewService.get(member, reviewedTask.id());
        assertThat(completedReview.status()).isEqualTo(Status.COMPLETED);
        var storedReviews = jdbcTemplate.queryForList("SELECT * FROM task_ai_reviews ORDER BY id");
        var storedTasks = jdbcTemplate.queryForList("SELECT * FROM tasks ORDER BY id");
        Long activityCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class);

        for (Instant requestTime : List.of(finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)), finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)).plusNanos(1))) {
            time.set(requestTime);
            for (Long taskId : List.of(reviewedTask.id(), unreviewedTask.id())) {
                mockMvc.perform(post(path(taskId)).with(as(member)).with(csrf().asHeader()))
                        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_WORK_CLOSED"));
            }
            for (UUID actor : List.of(member)) {
                mockMvc.perform(get(path(reviewedTask.id())).with(as(actor)))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(completedReview.id()))
                        .andExpect(jsonPath("$.status").value("COMPLETED"));
            }
            mockMvc.perform(get(path(unreviewedTask.id())).with(as(member)))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("AI_REVIEW_NOT_FOUND"));
        }
        assertThat(jdbcTemplate.queryForList("SELECT * FROM task_ai_reviews ORDER BY id")).isEqualTo(storedReviews);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM tasks ORDER BY id")).isEqualTo(storedTasks);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class)).isEqualTo(activityCount);
    }

    @Test @DisplayName("FINAL 마감 전에 접수한 대기 검토는 마감부터 호출하지 않고 실행 불가 실패로 조회한다")
    void failsQueuedReviewWhenFinalDeadlineArrives() throws Exception {
        TaskResponse task = task();
        text(task.id(), "검토할 자료");
        EvaluationRoundResponse finalRound = openFinalRound();
        time.set(finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)).minusSeconds(60));
        mockMvc.perform(post(path(task.id())).with(as(member)).with(csrf().asHeader()))
                .andExpect(status().isAccepted());
        doThrow(new AssertionError("마감된 대기 검토는 제공자를 호출할 수 없습니다.")).when(openAiReviewClient).review(any(), any());

        time.set(finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)));
        aiReviewWorker.processOne();

        mockMvc.perform(get(path(task.id())).with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureCode").value("REVIEW_NOT_EXECUTABLE"))
                .andExpect(jsonPath("$.failureDeliverableId").isEmpty())
                .andExpect(jsonPath("$.summary").isEmpty())
                .andExpect(jsonPath("$.strengths").isEmpty())
                .andExpect(jsonPath("$.findings").isEmpty())
                .andExpect(jsonPath("$.limitations").isEmpty());
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM task_ai_reviews WHERE task_id=?", String.class, task.id()))
                .isEqualTo("FAILED");
        mockMvc.perform(post(path(task.id())).with(as(member)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_WORK_CLOSED"));
        assertThat(current(task.id()).status()).isEqualTo(TaskStatus.TODO);
    }

    @Test @DisplayName("FINAL 마감 전에 시작한 모델 호출은 기한 내 결과를 보존하고 마감 후 재실행은 막는다")
    void keepsInFlightFeedbackAfterFinalDeadline() throws Exception {
        TaskResponse task = task();
        text(task.id(), "검토할 자료");
        EvaluationRoundResponse finalRound = openFinalRound();
        time.set(finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)).minusSeconds(1));
        var submitted = aiReviewService.request(member, task.id());
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("검토 응답 대기 시간 초과");
            return completed(call.getArgument(0));
        }).when(openAiReviewClient).review(any(), any());
        var executor = Executors.newSingleThreadExecutor();
        try {
            var running = executor.submit(aiReviewWorker::processOne);
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            time.set(finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)));
            mockMvc.perform(post(path(task.id())).with(as(member)).with(csrf().asHeader()))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_WORK_CLOSED"));
            release.countDown();
            running.get(10, TimeUnit.SECONDS);

            for (UUID actor : List.of(member)) {
                mockMvc.perform(get(path(task.id())).with(as(actor)))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(submitted.response().id()))
                        .andExpect(jsonPath("$.status").value("COMPLETED"))
                        .andExpect(jsonPath("$.isCurrent").value(true)).andExpect(jsonPath("$.failureCode").isEmpty());
            }
            assertThat(current(task.id()).status()).isEqualTo(TaskStatus.TODO);
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test @DisplayName("MID만 마감된 스페이스에서는 FINAL 미설정 상태로 AI 검토를 실행할 수 있다")
    void allowsReviewAfterMidWithoutFinalRound() throws Exception {
        TaskResponse task = task();
        text(task.id(), "검토할 자료");
        LocalDateTime midOpensAt = at("2026-10-04T09:00:00");
        EvaluationRoundResponse mid = evaluationRoundService.create(manager, spaceId,
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, midOpensAt, midOpensAt.plusMinutes(1)));
        time.set(mid.opensAt().toInstant(ZoneOffset.ofHours(9)));
        processSchedulesAndGetRound(manager, mid.id());
        time.set(mid.closesAt().toInstant(ZoneOffset.ofHours(9)));
        evaluationRoundLifecycleWorker.processScheduledRounds();

        mockMvc.perform(post(path(task.id())).with(as(member)).with(csrf().asHeader()))
                .andExpect(status().isAccepted());
        aiReviewWorker.processOne();

        mockMvc.perform(get(path(task.id())).with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test @DisplayName("OPEN FINAL 마감을 늦추거나 앞당기면 AI 검토도 변경된 마감 시각을 따른다")
    void followsRevisedFinalClosingTime() throws Exception {
        TaskResponse task = task();
        text(task.id(), "검토할 자료");
        EvaluationRoundResponse original = openFinalRound();
        EvaluationRoundResponse extended = evaluationRoundService.update(manager, original.id(),
                new UpdateEvaluationRoundRequest(null, original.closesAt().plusMinutes(2), original.version()));
        time.set(original.closesAt().toInstant(ZoneOffset.ofHours(9)));

        mockMvc.perform(post(path(task.id())).with(as(member)).with(csrf().asHeader()))
                .andExpect(status().isAccepted());
        aiReviewWorker.processOne();
        assertThat(aiReviewService.get(member, task.id()).status()).isEqualTo(Status.COMPLETED);
        LocalDateTime earlierClosingTime = original.closesAt().plusSeconds(30);
        evaluationRoundService.update(manager, original.id(), new UpdateEvaluationRoundRequest(null, earlierClosingTime, extended.version()));
        time.set(earlierClosingTime.toInstant(ZoneOffset.ofHours(9)));

        mockMvc.perform(post(path(task.id())).with(as(member)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_WORK_CLOSED"));
        assertThat(aiReviewService.get(member, task.id()).status()).isEqualTo(Status.COMPLETED);
    }

    @Test @DisplayName("산출물 집합·본문·파일 교체는 무효화하고 저장 실패는 자료와 현재 결과를 함께 롤백한다")
    void deliverableChangesAndRollback() throws Exception {
        TaskResponse task = task();
        var material = text(task.id(), "자료");
        aiReviewService.request(member, task.id()); aiReviewWorker.processOne();
        assertThatThrownBy(() -> new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
            deliverableCommandService.update(member, material.id(), update("{\"expectedVersion\":0,\"text\":\"롤백 자료\"}"), null);
            throw new IllegalStateException("저장 실패");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isTrue();
        assertThat(deliverableQueryService.getDeliverables(member, teamId, task.id(), 0, 20).get(0).text()).isEqualTo("자료");
        deliverableCommandService.delete(member, material.id(), 0L);
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isFalse();
        var uploaded = deliverableCommandService.createFileDeliverable(member, teamId, new UploadDeliverableRequest(task.id(), "파일", null), file("원본"));
        time.set(START.plusSeconds(60)); aiReviewService.request(member, task.id()); aiReviewWorker.processOne();
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isTrue();
        deliverableCommandService.update(member, uploaded.id(), update("{\"expectedVersion\":0}"), file("원본"));
        assertThat(aiReviewService.get(member, task.id()).isCurrent()).isFalse();
    }

    private UUID user(String subject) { return authService.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id(); }
    private EvaluationRoundResponse openFinalRound() {
        LocalDateTime midOpensAt = at("2026-10-04T09:00:00");
        EvaluationRoundResponse mid = evaluationRoundService.create(manager, spaceId,
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, midOpensAt, midOpensAt.plusMinutes(1)));
        EvaluationRoundResponse finalRound = evaluationRoundService.create(manager, spaceId,
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusMinutes(3)));
        time.set(mid.opensAt().toInstant(ZoneOffset.ofHours(9)));
        processSchedulesAndGetRound(manager, mid.id());
        time.set(finalRound.opensAt().toInstant(ZoneOffset.ofHours(9)));
        return processSchedulesAndGetRound(manager, finalRound.id());
    }
    private TaskResponse task() {
        return taskCommandService.createTask(member, teamId, new CreateTaskRequest("작업", "자료를 정리합니다", 30, (at("2026-10-10T09:00:00")).minusDays(1), at("2026-10-10T09:00:00"), List.of(new TaskAssigneeRequest(member, 100))));
    }
    private TaskResponse current(Long id) { return taskQueryService.getTask(member, id).task(); }
    private DeliverableResponse text(Long taskId, String value) { return deliverableCommandService.createTextDeliverable(member, teamId, new CreateDeliverableRequest(taskId, "결과", null, value)); }
    private String path(Long id) { return "/api/tasks/" + id + "/ai-review"; }
    private URI uri(String path) { return URI.create("http://localhost:" + port + path); }
    private LocalDateTime at(String value) { return LocalDateTime.parse(value); }
    private UpdateTaskContributionRequest contribution(Long version) {
        var request = new UpdateTaskContributionRequest(); request.setExpectedVersion(version); request.setContributionDescription("실제 작업 수행 결과를 정리했습니다"); return request;
    }
    private UpdateDeliverableRequest update(String json) {
        try { return jsonMapper.readValue(json, UpdateDeliverableRequest.class); }
        catch (Exception failure) { throw new IllegalStateException(failure); }
    }
    private MockMultipartFile file(String text) { return new MockMultipartFile("file", "work.txt", "text/plain", text.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
    private String completed(ReviewInput input) throws Exception {
        var source = input.sources().get(0);
        var reference = new Reference(source.id(), source.text(), source.text() == null ? "파일 내용 확인" : null, null);
        return jsonMapper.writeValueAsString(new com.fairplay.ai.service.ReviewResultValidator.ModelResult(Status.COMPLETED,
                "자료의 내용을 확인했습니다.", List.of(new Strength("요구에 맞는 내용을 작성했습니다.", List.of(reference))), List.of(), List.of(), null, null));
    }
    private RequestPostProcessor as(UUID id) { return authentication(new UsernamePasswordAuthenticationToken(id.toString(), "", List.of(new SimpleGrantedAuthority("ROLE_USER")))); }
    private void completeTask(Long taskId) {
        var description = new UpdateTaskContributionRequest();
        description.setExpectedVersion(current(taskId).version());
        description.setContributionDescription("제출 자료의 내용을 작성하고 결과를 확인했습니다.");
        taskCommandService.updateContribution(member, taskId, description);
        taskCommandService.updateTask(member, taskId, new UpdateTaskRequest(current(taskId).version(), null, null, null, null, null, TaskStatus.DONE, null, null));
    }

    private void assertCode(Runnable action, String code) { assertThatThrownBy(action::run).isInstanceOf(ApiException.class).extracting(failure -> ((ApiException) failure).getCode()).isEqualTo(code); }
    private static Path temporaryRoot() { try { return Files.createTempDirectory("fairplay-ai-review-"); } catch (Exception failure) { throw new IllegalStateException(failure); } }
}
