package com.fairplay.task;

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
import java.util.Map.Entry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TaskHttpIntegrationTest extends PostgresIntegrationTest {
    @TestConfiguration
    static class FixedTime {
        @Bean @Primary
        Clock testClock() {
            return Clock.fixed(Instant.parse("2026-10-03T12:00:00Z"), ZoneOffset.ofHours(9));
        }
    }

    @LocalServerPort int port;
    @Autowired JsonMapper jsonMapper;
    @MockitoBean GoogleOAuthClient googleOAuthClient;

    @Test
    @DisplayName("실제 HTTP·세션·CSRF로 가입 후 작업 생성·상태 변경·권한 오류·버전 충돌·상세·완전 삭제를 확인한다")
    void runsTaskFlowOverHttp() throws Exception {
        when(googleOAuthClient.authenticate("leader-code")).thenReturn(new GoogleIdentity("leader", "leader@example.com", "리더"));
        when(googleOAuthClient.authenticate("member-code")).thenReturn(new GoogleIdentity("member", "member@example.com", "팀원"));
        Browser leader = new Browser();
        Browser member = new Browser();
        JsonNode leaderUser = leader.login("leader-code");
        JsonNode memberUser = member.login("member-code");
        String space = leader.request("POST", "/api/spaces", """
                {"name":"작업 공간","startAt":"2026-11-01T09:00:00","endAt":"2026-12-01T09:00:00"}
                """, 201).get("id").asText();
        leader.request("PATCH", "/api/spaces/" + space + "/team-building-period", """
                {"teamBuildingOpensAt":"2026-10-02T09:00:00","teamBuildingClosesAt":"2026-10-04T09:00:00","expectedVersion":0}
                """, 200);
        JsonNode code = leader.request("POST", "/api/spaces/" + space + "/join-code", "{\"expirationMinutes\":60}", 201);
        member.request("POST", "/api/spaces/join", "{\"code\":\"" + code.get("code").asText() + "\"}", 200);
        String team = leader.request("POST", "/api/spaces/" + space + "/teams", "{\"name\":\"작업 팀\"}", 201).get("id").asText();
        String soloTask = """
                {"title":"첫 작업","description":"설명","estimatedMinutes":30,"startAt":"2026-09-01T09:00:00","dueAt":"2026-10-10T09:00:00",
                 "assignees":[{"userId":"%s","allocationPercent":100}]}
                """.formatted(leaderUser.get("id").asText(), memberUser.get("id").asText());
        assertThat(leader.request("GET", "/api/teams/" + team, null, 200).get("canCreateTask").asBoolean()).isFalse();
        assertThat(leader.request("POST", "/api/teams/" + team + "/tasks", soloTask, 409).get("code").asText())
                .isEqualTo("INSUFFICIENT_TEAM_MEMBERS");
        member.request("POST", "/api/teams/" + team + "/applications", "{}", 204);
        String application = leader.request("GET", "/api/teams/" + team + "/applications", null, 200)
                .get(0).get("id").asText();
        assertThat(leader.request("POST", "/api/teams/" + team + "/tasks", soloTask, 409).get("code").asText())
                .isEqualTo("INSUFFICIENT_TEAM_MEMBERS");
        assertThat(leader.request("GET", "/api/teams/" + team + "/tasks", null, 200)).isEmpty();
        leader.request("PATCH", "/api/team-applications/" + application, "{\"status\":\"APPROVED\"}", 204);
        assertThat(member.request("GET", "/api/teams/" + team, null, 200).get("canCreateTask").asBoolean()).isTrue();

        JsonNode task = member.request("POST", "/api/teams/" + team + "/tasks", """
                {"title":"회원 탈퇴","description":"정책 반영","estimatedMinutes":90,"startAt":"2026-09-01T09:00:00","dueAt":"2026-10-10T18:00:00",
                 "assignees":[{"userId":"%s","allocationPercent":100}]}
                """.formatted(memberUser.get("id").asText(), leaderUser.get("id").asText()), 201);
        String taskId = task.get("id").asText();
        JsonNode todoPage = member.request("GET", "/api/me/todos", null, 200);
        assertThat(todoPage.get("totalCount").asLong()).isEqualTo(1);
        JsonNode todo = todoPage.get("items").get(0);
        assertThat(todo.get("type").asText()).isEqualTo("TASK");
        assertThat(todo.get("task").get("taskId").asText()).isEqualTo(taskId);
        assertThat(todo.get("evaluation").isNull()).isTrue();
        assertThat(task.get("version").asLong()).isZero();
        assertThat(task.get("lastActivityAt")).isEqualTo(task.get("createdAt"));
        assertThat(task.get("dueAt").asText()).isEqualTo("2026-10-10T18:00:00");
        assertThat(task.properties()).extracting(Entry::getKey).containsExactlyInAnyOrder(
                "id", "teamId", "title", "description", "weight", "estimatedMinutes", "startAt", "dueAt", "status", "version",
                "createdAt", "updatedAt", "lastActivityAt", "completedAt", "assignees", "completionBlockReason");
        assertThat(task.get("completionBlockReason").asText()).isEqualTo("INVALID_TASK_STATE");
        JsonNode active = member.request("PATCH", "/api/tasks/" + taskId,
                "{\"expectedVersion\":0,\"status\":\"IN_PROGRESS\"}", 200);
        assertThat(active.get("completionBlockReason").asText()).isEqualTo("CONTRIBUTION_DESCRIPTION_REQUIRED");
        JsonNode assigneeEdit = member.request("PATCH", "/api/tasks/" + taskId, """
                {"expectedVersion":1,"title":"담당자 수정","description":"범위 조정","estimatedMinutes":150,
                 "assignees":[{"userId":"%s","allocationPercent":100}]}
                """.formatted(memberUser.get("id").asText()), 200);
        assertThat(assigneeEdit.get("version").asLong()).isEqualTo(2);
        assertThat(assigneeEdit.get("title").asText()).isEqualTo("담당자 수정");
        assertThat(assigneeEdit.get("description").asText()).isEqualTo("범위 조정");
        assertThat(assigneeEdit.get("weight").asInt()).isEqualTo(5);
        assertThat(assigneeEdit.get("dueAt").asText()).isEqualTo("2026-10-10T18:00:00");
        JsonNode edited = leader.request("PATCH", "/api/tasks/" + taskId,
                "{\"expectedVersion\":2,\"title\":\"리더 수정\"}", 200);
        assertThat(edited.get("version").asLong()).isEqualTo(3);
        assertThat(edited.get("completionBlockReason").asText()).isEqualTo("NOT_ASSIGNEE");
        assertThat(member.request("PATCH", "/api/tasks/" + taskId,
                "{\"expectedVersion\":2,\"status\":\"TODO\"}", 409).get("code").asText()).isEqualTo("VERSION_CONFLICT");
        assertThat(member.request("GET", "/api/tasks/" + taskId, null, 200).get("task").get("title").asText()).isEqualTo("리더 수정");
        assertThat(member.request("GET", "/api/teams/" + team + "/tasks", null, 200).size()).isEqualTo(1);

        JsonNode full = leader.request("POST", "/api/teams/" + team + "/tasks", """
                {"title":"공동 작업","description":"둘 다 담당","estimatedMinutes":30,"startAt":"2026-09-01T09:00:00","dueAt":"2026-10-10T09:00:00",
                 "assignees":[{"userId":"%s","allocationPercent":50},{"userId":"%s","allocationPercent":50}]}
                """.formatted(leaderUser.get("id").asText(), memberUser.get("id").asText(), leaderUser.get("id").asText()), 201);
        JsonNode fullActive = member.request("PATCH", "/api/tasks/" + full.get("id").asText(),
                "{\"expectedVersion\":0,\"status\":\"IN_PROGRESS\"}", 200);
        assertThat(fullActive.get("completionBlockReason").asText()).isEqualTo("CONTRIBUTION_DESCRIPTION_REQUIRED");
        JsonNode ownReview = leader.request("GET", "/api/tasks/" + full.get("id").asText(), null, 200).get("task");
        assertThat(ownReview.get("completionBlockReason").asText()).isEqualTo("CONTRIBUTION_DESCRIPTION_REQUIRED");
        leader.request("DELETE", "/api/tasks/" + full.get("id").asText() + "?expectedVersion=1", null, 204);
        member.request("DELETE", "/api/tasks/" + taskId + "?expectedVersion=3", null, 403);
        leader.request("DELETE", "/api/tasks/" + taskId + "?expectedVersion=3", null, 204);
        member.request("GET", "/api/tasks/" + taskId, null, 404);
        assertThat(member.request("GET", "/api/teams/" + team + "/tasks", null, 200)).isEmpty();
        leader.request("POST", "/api/auth/logout", "{}", 204);
        leader.request("GET", "/api/tasks/" + taskId, null, 401);
        member.request("POST", "/api/auth/logout", "{}", 204);
    }

    private class Browser {
        private final HttpClient client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5)).build();
        private String token;

        JsonNode login(String code) throws Exception {
            token = request("GET", "/api/auth/csrf", null, 200).get("token").asText();
            JsonNode user = request("POST", "/api/auth/google", "{\"code\":\"" + code + "\"}", 200);
            token = request("GET", "/api/auth/csrf", null, 200).get("token").asText();
            return user;
        }

        JsonNode request(String method, String path, String body, int expectedStatus) throws Exception {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .timeout(Duration.ofSeconds(10));
            if (!method.equals("GET")) request.header("X-CSRF-TOKEN", token);
            if (body != null) request.header("Content-Type", "application/json");
            request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(method + " " + path).isEqualTo(expectedStatus);
            return response.body().isBlank() ? null : jsonMapper.readTree(response.body());
        }
    }
}
