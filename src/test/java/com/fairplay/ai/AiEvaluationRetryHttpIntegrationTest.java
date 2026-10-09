package com.fairplay.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.client.EvaluationClient;
import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.service.AiEvaluationWorker;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.support.PostgresIntegrationTest;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.ai.enabled=true", "app.ai.model=http-test-model", "app.ai.supported-extensions=txt",
        "app.ai.scheduling-enabled=false"})
class AiEvaluationRetryHttpIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-09T00:00:00Z");
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired AiEvaluationWorker worker;
    @MockitoBean GoogleOAuthClient google;
    @MockitoBean EvaluationClient evaluator;
    @MockitoBean Clock clock;

    @Test @DisplayName("실제 HTTP 세션·CSRF로 담당자 기술 복구를 예약하고 같은 평가의 결과를 조회한다")
    void retriesThroughAuthenticatedHttpSession() throws Exception {
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(NOW);
        for (String name : List.of("manager", "leader", "member")) {
            when(google.authenticate(name)).thenReturn(new GoogleIdentity(name, name + "@example.com", name));
        }
        Browser manager = new Browser(), leader = new Browser(), member = new Browser();
        manager.login("manager");
        String leaderId = leader.login("leader").path("id").asText();
        String memberId = member.login("member").path("id").asText();
        String spaceId = manager.request("POST", "/api/spaces", """
                {"name":"기술 복구 공간","startAt":"2026-10-01T00:00:00Z","endAt":"2026-12-01T00:00:00Z"}
                """, 201).path("id").asText();
        manager.request("PATCH", "/api/spaces/" + spaceId + "/team-building-period", """
                {"teamBuildingOpensAt":"2026-10-08T00:00:00Z","teamBuildingClosesAt":"2026-10-10T00:00:00Z","expectedVersion":0}
                """, 200);
        String code = manager.request("POST", "/api/spaces/" + spaceId + "/join-code",
                "{\"expirationMinutes\":60}", 201).path("code").asText();
        for (Browser browser : List.of(leader, member)) {
            browser.request("POST", "/api/spaces/join", "{\"code\":\"" + code + "\"}", 200);
        }
        String teamId = leader.request("POST", "/api/spaces/" + spaceId + "/teams",
                "{\"name\":\"기술 복구 팀\"}", 201).path("id").asText();
        String applicationId = member.request("POST", "/api/teams/" + teamId + "/applications", "{}", 201)
                .path("id").asText();
        leader.request("PATCH", "/api/team-applications/" + applicationId, "{\"status\":\"APPROVED\"}", 200);
        String taskId = member.request("POST", "/api/teams/" + teamId + "/tasks", """
                {"title":"설문 보고서","description":"집계와 개선안을 정리합니다","weight":3,"dueAt":"2026-10-15T00:00:00Z",
                 "assignees":[{"userId":"%s","allocationPercent":100}],"completionReviewerId":"%s"}
                """.formatted(memberId, leaderId), 201).path("id").asText();
        member.request("PATCH", "/api/tasks/" + taskId, "{\"expectedVersion\":0,\"status\":\"IN_PROGRESS\"}", 200);
        member.request("POST", "/api/teams/" + teamId + "/deliverables", """
                {"taskId":%s,"title":"설문 결과","category":"OTHER","type":"TEXT","text":"문항별 집계와 개선안"}
                """.formatted(taskId), 201);
        String approvalId = member.request("POST", "/api/tasks/" + taskId + "/completion-requests",
                "{\"expectedVersion\":2}", 201).path("id").asText();
        leader.request("POST", "/api/approvals/" + approvalId + "/approve", null, 200);
        String queryPath = "/api/tasks/" + taskId + "/ai-evaluation";
        String retryPath = queryPath + "/retry";
        when(evaluator.evaluate(any(), anyString())).thenThrow(new EvaluationFailure(FailureCode.UPSTREAM_UNAVAILABLE));
        for (long delay : List.of(0L, 60L, 360L)) {
            when(clock.instant()).thenReturn(NOW.plusSeconds(delay));
            assertThat(worker.processOne(evaluator)).isTrue();
        }
        JsonNode before = member.request("GET", queryPath, null, 200);
        assertThat(before.path("status").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(member.send("POST", retryPath, null, null).statusCode()).isEqualTo(403);
        assertThat(member.send("POST", retryPath, null, "wrong-token").statusCode()).isEqualTo(403);
        for (Browser denied : List.of(manager, leader)) {
            assertThat(denied.request("POST", retryPath, null, 403).path("code").asText()).isEqualTo("FORBIDDEN");
        }
        Browser anonymous = new Browser();
        anonymous.refreshCsrf();
        assertThat(anonymous.request("POST", retryPath, null, 401).path("code").asText()).isEqualTo("UNAUTHORIZED");
        clearInvocations(evaluator);
        JsonNode scheduled = member.request("POST", retryPath, "{\"model\":\"ignored-model\",\"score\":100}", 202);
        for (String identity : List.of("id", "taskId", "approvalId", "model", "createdAt")) {
            assertThat(scheduled.path(identity)).isEqualTo(before.path(identity));
        }
        assertThat(scheduled.path("status").asText()).isEqualTo("PENDING");
        for (String empty : List.of("score", "reason", "failureCode")) assertThat(scheduled.path(empty).isNull()).isTrue();
        for (String empty : List.of("criteria", "unverified")) assertThat(scheduled.path(empty)).isEmpty();
        String multipartBody = "--request-boundary\r\nContent-Disposition: form-data; name=\"score\"\r\n\r\n100\r\n--request-boundary--\r\n";
        for (String contentType : List.of("application/json", "text/plain", "application/x-www-form-urlencoded",
                "multipart/form-data; boundary=request-boundary")) {
            String body = contentType.startsWith("multipart/") ? multipartBody
                    : contentType.equals("application/json") ? "{\"score\":100}" : "score=100";
            HttpResponse<String> duplicate = member.send("POST", retryPath, body, member.csrfToken, contentType);
            assertThat(duplicate.statusCode()).as(contentType + ": " + duplicate.body()).isEqualTo(409);
            assertThat(mapper.readTree(duplicate.body()).path("code").asText()).isEqualTo("AI_EVALUATION_IN_PROGRESS");
            assertThat(member.request("GET", queryPath, null, 200)).isEqualTo(scheduled);
        }
        verifyNoInteractions(evaluator);
        assertThat(member.request("POST", retryPath, null, 409).path("code").asText()).isEqualTo("AI_EVALUATION_IN_PROGRESS");
        doReturn(EvaluationResultValidatorTest.success(0)).when(evaluator).evaluate(any(), anyString());
        assertThat(worker.processOne(evaluator)).isTrue();
        JsonNode completed = member.request("GET", queryPath, null, 200);
        assertThat(completed.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(completed.path("score").decimalValue()).isEqualByComparingTo("0");
        assertThat(member.request("POST", retryPath, null, 409).path("code").asText()).isEqualTo("AI_EVALUATION_ALREADY_COMPLETED");
        member.request("POST", "/api/auth/logout", null, 204);
        member.refreshCsrf();
        assertThat(member.request("POST", retryPath, null, 401).path("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    private class Browser {
        private final HttpClient client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        private String csrfToken;
        JsonNode login(String code) throws Exception {
            refreshCsrf();
            JsonNode user = request("POST", "/api/auth/google", "{\"code\":\"" + code + "\"}", 200);
            refreshCsrf();
            return user;
        }
        void refreshCsrf() throws Exception { csrfToken = request("GET", "/api/auth/csrf", null, 200).path("token").asText(); }
        JsonNode request(String method, String path, String body, int expectedStatus) throws Exception {
            HttpResponse<String> response = send(method, path, body, csrfToken);
            assertThat(response.statusCode()).as(method + " " + path + ": " + response.body()).isEqualTo(expectedStatus);
            return response.body().isBlank() ? null : mapper.readTree(response.body());
        }
        HttpResponse<String> send(String method, String path, String body, String token) throws Exception {
            return send(method, path, body, token, body == null ? null : "application/json");
        }
        HttpResponse<String> send(String method, String path, String body, String token, String contentType) throws Exception {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10));
            if (token != null && !method.equals("GET")) request.header("X-CSRF-TOKEN", token);
            if (contentType != null) request.header("Content-Type", contentType);
            return client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
