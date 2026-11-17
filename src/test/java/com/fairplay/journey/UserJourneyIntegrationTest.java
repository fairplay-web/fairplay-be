package com.fairplay.journey;

import com.fairplay.ai.client.OpenAiReviewClient;
import com.fairplay.ai.client.ReviewInput;
import com.fairplay.ai.dto.AiReviewResponse.Reference;
import com.fairplay.ai.dto.AiReviewResponse.Status;
import com.fairplay.ai.dto.AiReviewResponse.Strength;
import com.fairplay.ai.service.AiReviewWorker;
import com.fairplay.ai.service.ReviewResultValidator.ModelResult;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.evaluation.service.EvaluationRoundLifecycleWorker;
import com.fairplay.support.PostgresIntegrationTest;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.ai-review.enabled=true", "app.ai-review.openai-api-key=test-key",
        "app.ai-review.supported-extensions=txt"})
class UserJourneyIntegrationTest extends PostgresIntegrationTest {
    private static final Instant START = Instant.parse("2026-10-15T00:00:00Z");
    private static final String ORIGIN = "http://localhost:3000";
    private static final String PRIVATE_REASON = "자료를 함께 정리하고 의견을 구체적으로 공유했습니다.";
    private static final String FILE_TEXT = "설문 응답 20건을 문항별로 집계한 원본 자료입니다.";
    private static final Path STORAGE = temporaryStorage();

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) {
        registry.add("app.deliverables.storage-root", STORAGE::toString);
    }

    @LocalServerPort int port;
    @Autowired JsonMapper jsonMapper;
    @Autowired AiReviewWorker aiReviewWorker;
    @Autowired EvaluationRoundLifecycleWorker evaluationRoundLifecycleWorker;
    @Autowired FileCleanupService fileCleanupService;
    @MockitoBean GoogleOAuthClient googleOAuthClient;
    @MockitoBean OpenAiReviewClient openAiReviewClient;
    @MockitoBean Clock clock;
    private final AtomicReference<Instant> time = new AtomicReference<>(START);
    private int requestCount;

    @BeforeEach
    void prepareExternalResponsesAndTime() throws Exception {
        time.set(START);
        requestCount = 0;
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        when(clock.instant()).thenAnswer(ignored -> time.get());
        when(openAiReviewClient.review(any(), any())).thenAnswer(invocation -> {
            ReviewInput input = invocation.getArgument(0);
            ReviewInput.Source source = input.sources().stream().filter(item -> item.text() != null).findFirst().orElseThrow();
            return jsonMapper.writeValueAsString(new ModelResult(Status.COMPLETED,
                    "설문 집계와 개선안의 연결을 확인했습니다.",
                    List.of(new Strength("문항별 집계가 제시되어 있습니다.",
                            List.of(new Reference(source.id(), source.text(), null, null)))),
                    List.of(), List.of(), null, null));
        });
    }

    @AfterEach
    void removeTemporaryFiles() throws IOException {
        try (var paths = Files.walk(STORAGE)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) Files.delete(path);
        }
        System.out.println("사용자 흐름 HTTP 요청 검증: " + requestCount + "건");
    }

    @AfterAll
    static void removeTemporaryStorage() throws IOException {
        try (var paths = Files.walk(STORAGE)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    @Test
    @DisplayName("로그인한 팀원이 산출물을 보완·완료하고 MID·FINAL 제출 후 관리자가 리포트를 공개한다")
    void completesProjectFromLoginThroughPublishedReport() throws Exception {
        Actor manager = login("manager");
        Actor leader = login("leader");
        Actor member = login("member");
        Actor otherMember = login("otherMember");
        Actor outsider = login("outsider");
        long spaceId = createSpace(manager);
        assertThat(manager.get("/api/spaces/" + spaceId, 200).get("myRole").asText()).isEqualTo("MANAGER");
        invite(manager, spaceId, List.of(leader, member, otherMember));
        leader.error("POST", "/api/spaces/" + spaceId + "/teams", Map.of("name", "설문 팀"),
                409, "TEAM_BUILDING_NOT_CONFIGURED");
        configureTeamBuilding(manager, spaceId);
        long teamId = leader.post("/api/spaces/" + spaceId + "/teams", Map.of("name", "설문 팀"), 201).get("id").asLong();
        leader.error("POST", taskList(teamId), taskBody(leader), 409, "INSUFFICIENT_TEAM_MEMBERS");
        joinTeam(leader, member, teamId);
        joinTeam(leader, otherMember, teamId);
        member.error("POST", "/api/spaces/" + spaceId + "/teams", Map.of("name", "중복 팀"), 409, "ALREADY_TEAM_MEMBER");
        outsider.error("GET", taskList(teamId), null, 403, "FORBIDDEN");
        assertThat(leader.get("/api/teams/" + teamId + "/members", 200)).hasSize(3);

        JsonNode created = member.post(taskList(teamId), taskBody(leader, member), 201);
        assertThat(created.get("startAt").asText()).isEqualTo(koreanTime(START.plusSeconds(300)));
        long taskId = created.get("id").asLong();
        member.patch(taskPath(taskId), Map.of("expectedVersion", created.get("version").asLong(),
                "status", "IN_PROGRESS", "description", "설문 20건을 문항별로 집계하고 주요 발견과 개선안을 보고서로 정리합니다."), 200);
        leader.error("PATCH", taskPath(taskId), completionBody(leader, taskId),
                409, "CONTRIBUTION_DESCRIPTION_REQUIRED");
        contribute(leader, taskId, "문항별 응답 수와 비율을 집계하고 주요 발견을 정리했습니다.");
        contribute(member, taskId, "주요 발견을 바탕으로 서비스 개선안을 작성하고 보고서를 교정했습니다.");
        leader.error("PATCH", taskPath(taskId), completionBody(leader, taskId), 409, "DELIVERABLE_REQUIRED");
        JsonNode text = leader.post("/api/teams/" + teamId + "/deliverables", Map.of("taskId", taskId,
                "title", "설문 분석 보고서", "text", "20명의 설문 응답을 집계하고 서비스 개선안 세 가지를 정리했습니다."), 201);
        JsonNode file = member.multipart("POST", "/api/teams/" + teamId + "/deliverables/files",
                Map.of("taskId", taskId, "title", "응답 집계 자료"), FILE_TEXT, 201);
        assertThat(manager.download(file.get("file").get("downloadPath").asText())).isEqualTo(FILE_TEXT);
        assertThat(leader.get(taskPath(taskId), 200).get("deliverableSummary")).hasSize(2);

        String reviewPath = taskPath(taskId) + "/ai-review";
        manager.error("POST", reviewPath, null, 403, "FORBIDDEN");
        assertThat(member.post(reviewPath, null, 202).get("status").asText()).isEqualTo("PENDING");
        aiReviewWorker.processOne();
        JsonNode feedback = member.get(reviewPath, 200);
        assertThat(feedback.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(feedback.get("isCurrent").asBoolean()).isTrue();
        assertThat(feedback.get("strengths").get(0).get("references").get(0).get("deliverableId").asLong()).isEqualTo(text.get("id").asLong());

        leader.patch(taskPath(taskId), completionBody(leader, taskId), 200);
        leader.error("PATCH", "/api/deliverables/" + text.get("id").asLong(),
                Map.of("expectedVersion", text.get("version").asLong(), "text", "완료 상태 수정"), 409, "TASK_LOCKED");
        manager.error("PATCH", taskPath(taskId), Map.of("expectedVersion", expectedTaskVersion(leader, taskId).get("expectedVersion"), "status", "REVISING"), 403, "FORBIDDEN");
        leader.patch(taskPath(taskId), Map.of("expectedVersion", expectedTaskVersion(leader, taskId).get("expectedVersion"), "status", "REVISING"), 200);
        leader.patch("/api/deliverables/" + text.get("id").asLong(), Map.of("expectedVersion", text.get("version").asLong(),
                "text", "20명의 설문 응답을 문항별로 집계하고 결과별 개선안과 우선순위를 정리했습니다."), 200);
        assertThat(member.get(reviewPath, 200).get("isCurrent").asBoolean()).isFalse();
        member.patch(taskPath(taskId), completionBody(member, taskId), 200);
        assertDecimal(leader.get("/api/teams/" + teamId + "/my-work-summary", 200).get("myCompletedContributionRate"), "60");
        assertDecimal(member.get("/api/teams/" + teamId + "/my-work-summary", 200).get("myCompletedContributionRate"), "40");
        assertDecimal(dashboardTeam(manager, spaceId, teamId).get("completionRate"), "100");
        JsonNode contributions = manager.get("/api/teams/" + teamId + "/members/" + member.id + "/contributions", 200);
        assertThat(contributions).hasSize(1);
        assertThat(contributions.get(0).get("allocationPercent").asInt()).isEqualTo(40);
        assertThat(contributions.get(0).get("deliverableSummary")).hasSize(2);
        member.error("GET", "/api/teams/" + teamId + "/members/" + leader.id + "/contributions", null, 403, "FORBIDDEN");
        JsonNode managerTask = manager.get(taskPath(taskId), 200);
        assertThat(managerTask.get("task").get("id").asLong()).isEqualTo(taskId);
        assertThat(managerTask.get("task").get("completionBlockReason").asText()).isEqualTo("NOT_ASSIGNEE");
        assertThat(managerTask.get("deliverableSummary")).hasSize(2);
        assertThat(manager.get("/api/teams/" + teamId + "/tasks", 200)).hasSize(1);

        long midId = createRound(manager, spaceId, "MID", START.plusSeconds(3600), START.plusSeconds(7200));
        long finalId = createRound(manager, spaceId, "FINAL", START.plusSeconds(7200), START.plusSeconds(10800));
        time.set(START.plusSeconds(3600));
        evaluationRoundLifecycleWorker.processScheduledRounds();
        assertThat(manager.get("/api/spaces/" + spaceId + "/evaluation-rounds", 200).get(0).get("participantCount").asInt()).isEqualTo(3);
        member.error("DELETE", "/api/teams/" + teamId + "/members/me", null, 409, "MEMBERSHIP_LOCKED");
        completePeerRound(List.of(leader, member, otherMember), midId);
        manager.error("GET", roundPath(midId) + "/teams/" + teamId + "/responses", null, 409, "ROUND_NOT_CLOSED");
        time.set(START.plusSeconds(7200));
        assertThat(manager.get("/api/spaces/" + spaceId + "/evaluation-rounds", 200).get(1).get("status").asText()).isEqualTo("DRAFT");
        member.error("POST", taskList(teamId), taskBody(leader, member), 409, "TASK_WORK_CLOSED");
        leader.error("PATCH", "/api/deliverables/" + text.get("id").asLong(),
                Map.of("expectedVersion", 1, "text", "마감 후 수정을 시도합니다."), 409, "TASK_WORK_CLOSED");
        member.error("POST", reviewPath, null, 409, "TASK_WORK_CLOSED");
        assertThat(member.get(reviewPath, 200).get("status").asText()).isEqualTo("COMPLETED");
        evaluationRoundLifecycleWorker.processScheduledRounds();
        JsonNode midFeedback = member.get("/api/teams/" + teamId + "/mid-feedback", 200);
        assertThat(midFeedback.get("members")).hasSize(1);
        assertThat(midFeedback.get("members").get(0).get("userId").asText()).isEqualTo(member.id.toString());
        assertThat(manager.get("/api/teams/" + teamId + "/mid-feedback", 200).get("members")).hasSize(3);
        assertThat(manager.get(roundPath(midId) + "/teams/" + teamId + "/responses", 200).get("responses")).hasSize(6);
        member.error("GET", roundPath(midId) + "/teams/" + teamId + "/responses", null, 403, "FORBIDDEN");
        evaluationRoundLifecycleWorker.processScheduledRounds();
        time.set(START.plusSeconds(10799));
        completePeerRound(List.of(leader, member, otherMember), finalId);
        String reportPath = "/api/teams/" + teamId + "/report";
        String spaceReportsPath = "/api/spaces/" + spaceId + "/reports";
        manager.error("POST", spaceReportsPath, null, 409, "REPORT_INPUT_INCOMPLETE");
        time.set(START.plusSeconds(10800));
        assertThat(manager.get("/api/spaces/" + spaceId + "/evaluation-rounds", 200).get(1).get("status").asText()).isEqualTo("CLOSED");
        evaluationRoundLifecycleWorker.processScheduledRounds();

        assertThat(member.get(reportPath, 200).isNull()).isTrue();
        JsonNode generatedSpaceReports = manager.post(spaceReportsPath, null, 200);
        JsonNode generated = manager.get(reportPath, 200);
        long reportId = generated.get("id").asLong();
        assertThat(generated.get("status").asText()).isEqualTo("UNPUBLISHED");
        assertThat(generated.get("cutoffAt").asText()).isEqualTo(koreanTime(START.plusSeconds(7200)));
        assertDecimal(reportMember(generated, leader).get("totalScore"), "94.0");
        assertDecimal(reportMember(generated, member).get("totalScore"), "94.0");
        assertDecimal(reportMember(generated, otherMember).get("totalScore"), "24.0");
        assertThat(manager.post(spaceReportsPath, null, 200)).isEqualTo(generatedSpaceReports);
        assertThat(member.get(reportPath, 200).isNull()).isTrue();
        assertThat(dashboardTeam(manager, spaceId, teamId).get("reportStatus").asText()).isEqualTo("UNPUBLISHED");
        String publishPath = spaceReportsPath + "/publish";
        member.error("POST", publishPath, null, 403, "FORBIDDEN");
        JsonNode publishedSpaceReports = manager.post(publishPath, null, 200);
        assertThat(manager.post(publishPath, null, 200)).isEqualTo(publishedSpaceReports);
        JsonNode published = manager.get(reportPath, 200);
        JsonNode visible = member.get(reportPath, 200);
        assertThat(visible.get("status").asText()).isEqualTo("PUBLISHED");
        assertThat(visible.get("members")).hasSize(1);
        assertThat(visible.get("members").get(0)).isEqualTo(reportMember(published, member));
        assertThat(visible.toString()).doesNotContain(PRIVATE_REASON, FILE_TEXT);
        outsider.error("GET", reportPath, null, 403, "FORBIDDEN");
        JsonNode dashboard = dashboardTeam(manager, spaceId, teamId);
        assertThat(dashboard.get("reportId").asLong()).isEqualTo(reportId);
        assertThat(dashboard.get("reportStatus").asText()).isEqualTo("PUBLISHED");
        member.post("/api/auth/logout", null, 204);
        member.error("GET", "/api/me", null, 401, "UNAUTHORIZED");
    }

    @Test
    @DisplayName("리더가 후임을 지정해 탈퇴한 뒤 전원 담당 작업과 파일을 전원 동의로 팀과 함께 삭제한다")
    void transfersLeadershipAndDeletesTeamWithItsFiles() throws Exception {
        Actor manager = login("manager");
        Actor leader = login("leader");
        Actor successor = login("successor");
        Actor colleague = login("colleague");
        long spaceId = createSpace(manager);
        invite(manager, spaceId, List.of(leader, successor, colleague));
        configureTeamBuilding(manager, spaceId);
        long teamId = leader.post("/api/spaces/" + spaceId + "/teams", Map.of("name", "정리 팀"), 201).get("id").asLong();
        joinTeam(leader, successor, teamId);
        joinTeam(leader, colleague, teamId);
        leader.error("DELETE", "/api/teams/" + teamId + "/members/me", null, 400, "INVALID_NEXT_LEADER");
        leader.delete("/api/teams/" + teamId + "/members/me?nextLeaderId=" + successor.id, 204);
        JsonNode transferred = successor.get("/api/teams/" + teamId, 200);
        assertThat(transferred.get("leaderId").asText()).isEqualTo(successor.id.toString());
        assertThat(transferred.get("approvedMemberCount").asInt()).isEqualTo(2);
        leader.error("GET", taskList(teamId), null, 403, "FORBIDDEN");
        JsonNode task = successor.post(taskList(teamId), taskBody(successor, colleague), 201);
        long taskId = task.get("id").asLong();
        successor.patch(taskPath(taskId), Map.of("expectedVersion", task.get("version").asLong(), "status", "IN_PROGRESS"), 200);
        contribute(successor, taskId, "집계 기준과 보고서 구조를 설계하고 자료를 정리했습니다.");
        contribute(colleague, taskId, "문항별 집계표를 작성하고 결과의 누락을 검증했습니다.");
        JsonNode file = colleague.multipart("POST", "/api/teams/" + teamId + "/deliverables/files",
                Map.of("taskId", taskId, "title", "공동 수행 자료"), FILE_TEXT, 201);
        long deliverableId = file.get("id").asLong();
        String replacement = "20건의 설문 집계표와 검증 결과를 보완한 원본입니다.";
        colleague.multipart("PATCH", "/api/deliverables/" + deliverableId,
                Map.of("expectedVersion", file.get("version").asLong()), replacement, 200);
        assertThat(successor.download("/api/deliverables/" + deliverableId + "/file")).isEqualTo(replacement);
        assertThat(storedFileCount()).isEqualTo(2);
        fileCleanupService.processDueFileCleanupJobs();
        assertThat(storedFileCount()).isEqualTo(1);
        colleague.patch(taskPath(taskId), completionBody(colleague, taskId), 200);
        assertThat(colleague.get(taskPath(taskId), 200).get("task").get("status").asText()).isEqualTo("DONE");
        successor.post("/api/teams/" + teamId + "/deliverables",
                Map.of("title", "팀 공용 메모", "text", "팀 전원이 공유하는 작업 메모입니다."), 201);
        successor.multipart("POST", "/api/teams/" + teamId + "/deliverables/files",
                Map.of("title", "팀 공용 파일"), FILE_TEXT, 201);
        assertThat(storedFileCount()).isEqualTo(2);

        JsonNode deletion = successor.post("/api/teams/" + teamId + "/deletion-requests", null, 201);
        long requestId = deletion.get("id").asLong();
        assertThat(deletion.get("taskCount").asInt()).isEqualTo(1);
        assertThat(deletion.get("deliverableCount").asInt()).isEqualTo(3);
        assertThat(deletion.get("workFrozen").asBoolean()).isTrue();
        colleague.error("POST", taskList(teamId), taskBody(successor, colleague), 409, "TEAM_DELETION_IN_PROGRESS");
        successor.error("DELETE", deleteTeamPath(teamId, deletion), null, 409, "TEAM_DELETION_CONSENT_INCOMPLETE");
        JsonNode cancelled = colleague.put("/api/team-deletion-requests/" + requestId + "/consent", Map.of("agree", false), 200);
        assertThat(cancelled.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.get("workFrozen").asBoolean()).isFalse();
        deletion = successor.post("/api/teams/" + teamId + "/deletion-requests", null, 201);
        requestId = deletion.get("id").asLong();
        successor.put("/api/team-deletion-requests/" + requestId + "/consent", Map.of("agree", true), 200);
        colleague.put("/api/team-deletion-requests/" + requestId + "/consent", Map.of("agree", true), 200);
        JsonNode ready = successor.get("/api/teams/" + teamId + "/deletion-request", 200);
        assertThat(ready.get("status").asText()).isEqualTo("READY");
        assertThat(ready.get("canDelete").asBoolean()).isTrue();
        successor.delete(deleteTeamPath(teamId, ready), 204);
        successor.error("GET", taskPath(taskId), null, 404, "TASK_NOT_FOUND");
        assertThat(successor.get("/api/spaces/" + spaceId + "/teams", 200)).isEmpty();
        assertThat(manager.get("/api/spaces/" + spaceId + "/manager-dashboard", 200).get("totalTeamCount").asInt()).isZero();
        fileCleanupService.processDueFileCleanupJobs();
        assertThat(storedFileCount()).isZero();
    }

    private Actor login(String name) throws Exception {
        when(googleOAuthClient.authenticate(name + "-code")).thenReturn(new GoogleIdentity(name, name + "@example.com", name));
        Actor actor = new Actor(name);
        actor.refreshCsrf();
        String previousToken = actor.csrfToken;
        JsonNode identity = actor.post("/api/auth/google", Map.of("code", name + "-code"), 200);
        actor.id = UUID.fromString(identity.get("id").asText());
        actor.error("POST", "/api/auth/logout", null, 403, "INVALID_CSRF_TOKEN");
        actor.refreshCsrf();
        assertThat(actor.csrfToken).isNotEqualTo(previousToken);
        assertThat(actor.get("/api/me", 200).get("id").asText()).isEqualTo(actor.id.toString());
        return actor;
    }

    private long createSpace(Actor manager) throws Exception {
        return manager.post("/api/spaces", Map.of("name", "설문 프로젝트", "startAt", koreanTime(START),
                "endAt", koreanTime(START.plusSeconds(86400 * 30))), 201).get("id").asLong();
    }

    private void configureTeamBuilding(Actor manager, long spaceId) throws Exception {
        JsonNode space = manager.get("/api/spaces/" + spaceId, 200);
        manager.patch("/api/spaces/" + spaceId + "/team-building-period", Map.of("expectedVersion", space.get("version").asLong(),
                "teamBuildingOpensAt", koreanTime(START.minusSeconds(60)), "teamBuildingClosesAt", koreanTime(START.plusSeconds(3600))), 200);
    }

    private void invite(Actor manager, long spaceId, List<Actor> actors) throws Exception {
        String path = "/api/spaces/" + spaceId + "/join-code";
        JsonNode invitation = manager.post(path, Map.of("expirationMinutes", 60), 201);
        assertThat(manager.get(path, 200)).isEqualTo(invitation);
        for (Actor actor : actors) {
            JsonNode joined = actor.post("/api/spaces/join", Map.of("code", invitation.get("code").asText()), 200);
            assertThat(joined.get("myRole").asText()).isEqualTo("USER");
        }
        manager.post(path + "/revoke", null, 204);
        manager.error("GET", path, null, 404, "JOIN_CODE_NOT_FOUND");
    }

    private void joinTeam(Actor leader, Actor applicant, long teamId) throws Exception {
        applicant.post("/api/teams/" + teamId + "/applications", null, 204);
        JsonNode application = leader.get("/api/teams/" + teamId + "/applications", 200).get(0);
        assertThat(application.get("status").asText()).isEqualTo("PENDING");
        applicant.error("GET", taskList(teamId), null, 403, "FORBIDDEN");
        leader.patch("/api/team-applications/" + application.get("id").asLong(), Map.of("status", "APPROVED"), 204);
    }

    private Map<String, Object> taskBody(Actor firstAssignee, Actor... otherAssignees) {
        List<Map<String, Object>> assignees = otherAssignees.length == 0
                ? List.of(Map.of("userId", firstAssignee.id, "allocationPercent", 100))
                : List.of(Map.of("userId", firstAssignee.id, "allocationPercent", 60),
                        Map.of("userId", otherAssignees[0].id, "allocationPercent", 40));
        return Map.of("title", "설문 결과 보고서 작성", "description", "설문 응답을 집계하고 주요 발견과 개선안을 보고서로 정리합니다.",
                "estimatedMinutes", 150, "startAt", koreanTime(START.plusSeconds(300)), "dueAt", koreanTime(START.plusSeconds(1800)), "assignees", assignees);
    }

    private Map<String, Object> completionBody(Actor user, long taskId) throws Exception {
        return Map.of("expectedVersion", expectedTaskVersion(user, taskId).get("expectedVersion"), "status", "DONE");
    }

    private void contribute(Actor actor, long taskId, String description) throws Exception {
        actor.patch(taskPath(taskId) + "/contribution", Map.of("expectedVersion", expectedTaskVersion(actor, taskId).get("expectedVersion"),
                "contributionDescription", description), 200);
    }

    private Map<String, Long> expectedTaskVersion(Actor actor, long taskId) throws Exception {
        return Map.of("expectedVersion", actor.get(taskPath(taskId), 200).get("task").get("version").asLong());
    }

    private String koreanTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.ofHours(9)).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
    }

    private long createRound(Actor manager, long spaceId, String type, Instant opensAt, Instant closesAt) throws Exception {
        return manager.post("/api/spaces/" + spaceId + "/evaluation-rounds", Map.of("type", type,
                "opensAt", koreanTime(opensAt), "closesAt", koreanTime(closesAt)), 201).get("id").asLong();
    }

    private void completePeerRound(List<Actor> actors, long roundId) throws Exception {
        for (Actor evaluator : actors) {
            assertThat(hasEvaluationTodo(evaluator, roundId)).isTrue();
            JsonNode targets = evaluator.get(roundPath(roundId) + "/targets", 200);
            assertThat(targets).hasSize(actors.size() - 1);
            for (Actor target : actors) if (target != evaluator) {
                evaluator.put(roundPath(roundId) + "/responses/" + target.id, Map.of("scores", Map.of("taskExecution", 4,
                        "responsibility", 4, "collaboration", 4, "communication", 4), "reason", PRIVATE_REASON), 200);
            }
            assertThat(hasEvaluationTodo(evaluator, roundId)).isTrue();
            JsonNode submitted = evaluator.post(roundPath(roundId) + "/submit", null, 200);
            assertThat(hasEvaluationTodo(evaluator, roundId)).isFalse();
            assertThat(evaluator.post(roundPath(roundId) + "/submit", null, 200)).isEqualTo(submitted);
            assertThat(evaluator.get(roundPath(roundId) + "/responses/me", 200)).hasSize(actors.size() - 1);
        }
    }

    private boolean hasEvaluationTodo(Actor actor, long roundId) throws Exception {
        JsonNode page = actor.get("/api/me/todos", 200);
        assertThat(page.get("totalCount").asLong()).isEqualTo(page.get("items").size());
        for (JsonNode item : page.get("items")) {
            if (item.get("type").asText().equals("PEER_EVALUATION")
                    && item.get("evaluation").get("roundId").asLong() == roundId) return true;
        }
        return false;
    }

    private JsonNode dashboardTeam(Actor manager, long spaceId, long teamId) throws Exception {
        return manager.get("/api/spaces/" + spaceId + "/manager-dashboard?teamId=" + teamId, 200).get("teams").get(0);
    }

    private JsonNode reportMember(JsonNode report, Actor actor) {
        for (JsonNode member : report.get("members")) if (member.get("userId").asText().equals(actor.id.toString())) return member;
        throw new AssertionError("리포트 구성원이 없습니다: " + actor.name);
    }

    private long storedFileCount() throws IOException {
        try (var paths = Files.walk(STORAGE)) { return paths.filter(Files::isRegularFile).count(); }
    }

    private static String taskList(long teamId) { return "/api/teams/" + teamId + "/tasks"; }
    private static String taskPath(long taskId) { return "/api/tasks/" + taskId; }
    private static String roundPath(long roundId) { return "/api/evaluation-rounds/" + roundId; }
    private static String deleteTeamPath(long teamId, JsonNode request) {
        return "/api/teams/" + teamId + "?deletionRequestId=" + request.get("id").asLong() + "&expectedVersion=" + request.get("version").asLong();
    }
    private static void assertDecimal(JsonNode value, String expected) {
        assertThat(value.decimalValue()).isEqualByComparingTo(new BigDecimal(expected));
    }
    private static Path temporaryStorage() {
        try { return Files.createTempDirectory("fairplay-user-journey-"); }
        catch (IOException failure) { throw new IllegalStateException(failure); }
    }

    private final class Actor {
        private final String name;
        private final HttpClient browser = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();
        private UUID id;
        private String csrfToken;

        private Actor(String name) { this.name = name; }
        private void refreshCsrf() throws Exception { csrfToken = get("/api/auth/csrf", 200).get("token").asText(); }
        private JsonNode get(String path, int status) throws Exception { return exchange("GET", path, null, status); }
        private JsonNode post(String path, Object body, int status) throws Exception { return exchange("POST", path, body, status); }
        private JsonNode patch(String path, Object body, int status) throws Exception { return exchange("PATCH", path, body, status); }
        private JsonNode put(String path, Object body, int status) throws Exception { return exchange("PUT", path, body, status); }
        private void delete(String path, int status) throws Exception { exchange("DELETE", path, null, status); }
        private void error(String method, String path, Object body, int status, String code) throws Exception {
            assertThat(exchange(method, path, body, status).get("code").asText()).isEqualTo(code);
        }
        private JsonNode exchange(String method, String path, Object body, int status) throws Exception {
            HttpRequest.Builder request = request(path);
            if (body != null) request.header("Content-Type", "application/json");
            HttpRequest.BodyPublisher publisher = body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body));
            HttpResponse<String> response = send(request.method(method, publisher).build(), status);
            return response.body().isEmpty() ? jsonMapper.nullNode() : jsonMapper.readTree(response.body());
        }
        private JsonNode multipart(String method, String path, Object metadata, String text, int status) throws Exception {
            String boundary = "fairplay-" + UUID.randomUUID();
            String body = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"metadata\"\r\nContent-Type: application/json\r\n\r\n"
                    + jsonMapper.writeValueAsString(metadata) + "\r\n--" + boundary
                    + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"survey.txt\"\r\nContent-Type: text/plain\r\n\r\n"
                    + text + "\r\n--" + boundary + "--\r\n";
            HttpResponse<String> response = send(request(path).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .method(method, HttpRequest.BodyPublishers.ofByteArray(body.getBytes(StandardCharsets.UTF_8))).build(), status);
            return jsonMapper.readTree(response.body());
        }
        private String download(String path) throws Exception {
            HttpResponse<String> response = send(request(path).GET().build(), 200);
            assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
            assertThat(response.headers().firstValue("Cache-Control")).hasValue("private, no-store");
            return response.body();
        }
        private HttpRequest.Builder request(String path) {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .timeout(Duration.ofSeconds(10)).header("Origin", ORIGIN);
            if (csrfToken != null) request.header("X-CSRF-TOKEN", csrfToken);
            return request;
        }
        private HttpResponse<String> send(HttpRequest request, int status) throws Exception {
            HttpResponse<String> response = browser.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            requestCount++;
            assertThat(response.statusCode()).as("%s %s %s: %s", name, request.method(), request.uri().getPath(), response.body()).isEqualTo(status);
            assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).hasValue(ORIGIN);
            assertThat(response.headers().firstValue("Access-Control-Allow-Credentials")).hasValue("true");
            return response;
        }
    }
}
