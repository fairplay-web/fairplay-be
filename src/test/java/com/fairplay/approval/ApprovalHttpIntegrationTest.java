package com.fairplay.approval;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.support.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApprovalHttpIntegrationTest extends PostgresIntegrationTest {
    private static final Path FILE_ROOT = temporaryDirectory();

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.deliverables.storage-root", () -> FILE_ROOT.toString());
    }

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary
        Clock testClock() {
            return Clock.fixed(Instant.parse("2026-10-03T12:00:00Z"), ZoneOffset.UTC);
        }
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @MockitoBean GoogleOAuthClient google;

    @Test @DisplayName("실제 HTTP 세션·CSRF로 공동 수행 설명·파일·전원 담당 승인 예외·반려·재요청·승인을 확인한다")
    void runsCompleteApprovalFlowWithCurrentFiles() throws Exception {
        when(google.authenticate("leader-code")).thenReturn(new GoogleIdentity("leader", "leader@example.com", "리더"));
        when(google.authenticate("member-code")).thenReturn(new GoogleIdentity("member", "member@example.com", "팀원"));
        Browser leader = new Browser(), member = new Browser();
        String leaderId = leader.login("leader-code").get("id").asText();
        String memberId = member.login("member-code").get("id").asText();
        String spaceId = leader.request("POST", "/api/spaces", """
                {"name":"승인 공간","startAt":"2026-11-01T00:00:00Z","endAt":"2026-12-01T00:00:00Z"}
                """, 201).get("id").asText();
        leader.request("PATCH", "/api/spaces/" + spaceId + "/team-building-period", """
                {"teamBuildingOpensAt":"2026-10-02T00:00:00Z","teamBuildingClosesAt":"2026-10-04T00:00:00Z","expectedVersion":0}
                """, 200);
        String code = leader.request("POST", "/api/spaces/" + spaceId + "/join-code", "{\"expirationMinutes\":60}", 201).get("code").asText();
        member.request("POST", "/api/spaces/join", "{\"code\":\"" + code + "\"}", 200);
        String teamId = leader.request("POST", "/api/spaces/" + spaceId + "/teams", "{\"name\":\"팀\"}", 201).get("id").asText();
        String applicationId = member.request("POST", "/api/teams/" + teamId + "/applications", "{}", 201).get("id").asText();
        leader.request("PATCH", "/api/team-applications/" + applicationId, "{\"status\":\"APPROVED\"}", 200);
        String taskId = member.request("POST", "/api/teams/" + teamId + "/tasks", """
                {"title":"공동 결과물","description":"완료 조건과 분담","weight":3,"startAt":"2026-09-01T00:00:00Z","dueAt":"2026-10-10T00:00:00Z",
                 "assignees":[{"userId":"%s","allocationPercent":50},{"userId":"%s","allocationPercent":50}],
                 "completionReviewerId":"%s"}
                """.formatted(leaderId, memberId, leaderId), 201).get("id").asText();
        member.request("PATCH", "/api/tasks/" + taskId, "{\"expectedVersion\":0,\"status\":\"IN_PROGRESS\"}", 200);
        String requestPath = "/api/tasks/" + taskId + "/completion-requests";
        assertThat(member.request("POST", requestPath, "{\"expectedVersion\":1}", 409).get("code").asText())
                .isEqualTo("CONTRIBUTION_DESCRIPTION_REQUIRED");
        leader.request("PATCH", "/api/tasks/" + taskId + "/contribution",
                "{\"expectedVersion\":1,\"contributionDescription\":\"로그인 정책과 기획을 작성했습니다\"}", 200);
        member.request("PATCH", "/api/tasks/" + taskId + "/contribution",
                "{\"expectedVersion\":2,\"contributionDescription\":\"API 구현과 통합 테스트를 수행했습니다\"}", 200);
        String deliverableId = member.upload(teamId, taskId).get("id").asText();
        assertThat(leader.request("POST", requestPath, "{\"expectedVersion\":4}", 409).get("code").asText())
                .isEqualTo("REVIEWER_IS_REQUESTER");
        var requested = member.request("POST", requestPath, "{\"expectedVersion\":4}", 201);
        String approvalId = requested.get("id").asText();
        assertThat(requested.properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                "id", "taskId", "status", "requesterId", "reviewerId", "reason", "requestedAt", "decidedAt");
        assertThat(member.request("GET", "/api/teams/" + teamId + "/approvals", null, 200)).isEmpty();
        assertThat(leader.request("GET", "/api/teams/" + teamId + "/approvals", null, 200).size()).isEqualTo(1);
        member.request("POST", "/api/approvals/" + approvalId + "/approve", null, 403);
        member.request("PATCH", "/api/tasks/" + taskId + "/contribution",
                "{\"expectedVersion\":5,\"contributionDescription\":null}", 409);
        assertThat(member.replace(deliverableId, "검토 중 교체 금지", 409).get("code").asText()).isEqualTo("TASK_LOCKED");
        leader.request("POST", "/api/approvals/" + approvalId + "/reject", "{\"reason\":\"오류 처리 조건을 추가 보완해주세요\"}", 200);
        member.replace(deliverableId, "오류 처리를 보완한 최신 파일", 200);
        var history = member.request("GET", "/api/tasks/" + taskId + "/approvals", null, 200);
        assertThat(history.get(0).get("reason").asText()).isEqualTo("오류 처리 조건을 추가 보완해주세요");
        assertThat(history.get(0).size()).isEqualTo(8);
        String secondApprovalId = member.request("POST", requestPath, "{\"expectedVersion\":7}", 201).get("id").asText();
        leader.request("POST", "/api/approvals/" + secondApprovalId + "/approve", null, 200);
        leader.request("POST", "/api/approvals/" + secondApprovalId + "/approve", null, 200);
        var detail = member.request("GET", "/api/tasks/" + taskId, null, 200);
        assertThat(detail.get("task").get("status").asText()).isEqualTo("DONE");
        assertThat(detail.get("approvalStatus").asText()).isEqualTo("APPROVED");
        HttpResponse<String> file = leader.send("GET", "/api/deliverables/" + deliverableId + "/file", null, null, true);
        assertThat(file.statusCode()).isEqualTo(200);
        assertThat(file.body()).isEqualTo("오류 처리를 보완한 최신 파일");
        leader.request("POST", "/api/auth/logout", null, 204);
        leader.request("GET", "/api/teams/" + teamId + "/approvals", null, 401);
        HttpResponse<String> missingCsrf = member.send("POST", "/api/approvals/" + secondApprovalId + "/approve", null, null, false);
        assertThat(missingCsrf.statusCode()).isEqualTo(403);
        assertThat(mapper.readTree(missingCsrf.body()).get("code").asText()).isEqualTo("INVALID_CSRF_TOKEN");
    }

    private class Browser {
        private final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5)).build();
        private String token;

        JsonNode login(String code) throws Exception {
            token = request("GET", "/api/auth/csrf", null, 200).get("token").asText();
            JsonNode user = request("POST", "/api/auth/google", "{\"code\":\"" + code + "\"}", 200);
            token = request("GET", "/api/auth/csrf", null, 200).get("token").asText();
            return user;
        }

        JsonNode request(String method, String path, String body, int expectedStatus) throws Exception {
            HttpResponse<String> response = send(method, path, body, body == null ? null : "application/json", true);
            assertThat(response.statusCode()).as(method + " " + path + ": " + response.body()).isEqualTo(expectedStatus);
            return response.body().isBlank() ? null : mapper.readTree(response.body());
        }

        JsonNode upload(String teamId, String taskId) throws Exception {
            String body = "--fairplay-boundary\r\nContent-Disposition: form-data; name=\"metadata\"\r\n"
                    + "Content-Type: application/json\r\n\r\n{\"taskId\":" + taskId
                    + ",\"title\":\"산출물\",\"category\":\"DEVELOPMENT\"}\r\n"
                    + filePart("최초 파일") + "--fairplay-boundary--\r\n";
            HttpResponse<String> response = send("POST", "/api/teams/" + teamId + "/deliverables/files", body,
                    "multipart/form-data; boundary=fairplay-boundary", true);
            assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
            return mapper.readTree(response.body());
        }

        JsonNode replace(String deliverableId, String content, int expectedStatus) throws Exception {
            String body = "--fairplay-boundary\r\nContent-Disposition: form-data; name=\"metadata\"\r\n"
                    + "Content-Type: application/json\r\n\r\n{\"expectedVersion\":0}\r\n"
                    + filePart(content) + "--fairplay-boundary--\r\n";
            HttpResponse<String> response = send("PATCH", "/api/deliverables/" + deliverableId, body,
                    "multipart/form-data; boundary=fairplay-boundary", true);
            assertThat(response.statusCode()).as(response.body()).isEqualTo(expectedStatus);
            return mapper.readTree(response.body());
        }

        HttpResponse<String> send(String method, String path, String body, String contentType, boolean includeCsrf) throws Exception {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10));
            if (includeCsrf && !method.equals("GET")) request.header("X-CSRF-TOKEN", token);
            if (contentType != null) request.header("Content-Type", contentType);
            return client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                    .build(), HttpResponse.BodyHandlers.ofString());
        }

        private String filePart(String content) {
            return "--fairplay-boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"result.txt\"\r\n"
                    + "Content-Type: text/plain\r\n\r\n" + content + "\r\n";
        }
    }

    private static Path temporaryDirectory() {
        try { return Files.createTempDirectory("fairplay-approval-http-"); }
        catch (Exception exception) { throw new IllegalStateException(exception); }
    }
}
