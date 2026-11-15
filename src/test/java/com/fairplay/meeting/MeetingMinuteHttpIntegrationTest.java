package com.fairplay.meeting;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.support.PostgresIntegrationTest;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "app.ai-review.enabled=false")
class MeetingMinuteHttpIntegrationTest extends PostgresIntegrationTest {
    @LocalServerPort int port;
    @Autowired JsonMapper jsonMapper;
    @MockitoBean GoogleOAuthClient googleOAuthClient;
    @MockitoBean Clock clock;

    @Test @DisplayName("실제 HTTP 세션·CSRF로 회의록 CRUD·탈퇴 후 보존·남은 팀원 편집을 확인한다")
    void actualSessionAndCsrfFlow() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-10-27T03:00:00Z"));
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        when(googleOAuthClient.authenticate("leader-code")).thenReturn(new GoogleIdentity("leader", "leader@example.com", "리더"));
        when(googleOAuthClient.authenticate("member-code")).thenReturn(new GoogleIdentity("member", "member@example.com", "팀원"));
        Browser leader = new Browser(), member = new Browser();
        String leaderId = leader.login("leader-code").get("id").asText();
        String memberId = member.login("member-code").get("id").asText();
        String space = leader.request("POST", "/api/spaces", """
                {"name":"회의록 공간","startAt":"2026-10-01T00:00:00","endAt":"2026-12-01T00:00:00"}
                """, 201).get("id").asText();
        leader.request("PATCH", "/api/spaces/" + space + "/team-building-period", """
                {"teamBuildingOpensAt":"2026-10-26T00:00:00","teamBuildingClosesAt":"2026-10-28T00:00:00","expectedVersion":0}
                """, 200);
        String joinCode = leader.request("POST", "/api/spaces/" + space + "/join-code", "{\"expirationMinutes\":60}", 201)
                .get("code").asText();
        member.request("POST", "/api/spaces/join", "{\"code\":\"" + joinCode + "\"}", 200);
        String team = leader.request("POST", "/api/spaces/" + space + "/teams", "{\"name\":\"회의 팀\"}", 201)
                .get("id").asText();
        member.request("POST", "/api/teams/" + team + "/applications", "{}", 204);
        String application = leader.request("GET", "/api/teams/" + team + "/applications", null, 200)
                .get(0).get("id").asText();
        leader.request("PATCH", "/api/team-applications/" + application, "{\"status\":\"APPROVED\"}", 204);
        String collection = "/api/teams/" + team + "/meeting-minutes";
        JsonNode minute = leader.request("POST", collection, """
                {"title":"팀 회의","meetingAt":"2026-10-27T19:00:00","agenda":"안건","attendeeIds":["%s","%s"]}
                """.formatted(leaderId, memberId), 201);
        String path = "/api/meeting-minutes/" + minute.get("id").asText();
        member.request("PATCH", path, "{\"expectedVersion\":0,\"content\":\"공동 편집 원문\"}", 200);
        assertThat(member.request("GET", collection, null, 200).get(0).get("attendeeCount").asInt()).isEqualTo(2);
        assertThat(member.request("GET", path, null, 200).get("authorId").asText()).isEqualTo(leaderId);
        assertThat(member.raw("DELETE", path + "?expectedVersion=1", null, false, 403).get("code").asText())
                .isEqualTo("INVALID_CSRF_TOKEN");
        leader.request("DELETE", "/api/teams/" + team + "/members/me?nextLeaderId=" + memberId, null, 204);
        leader.request("GET", path, null, 403);
        assertThat(member.request("GET", path, null, 200).get("attendees")).hasSize(2);
        JsonNode updated = member.request("PATCH", path, "{\"expectedVersion\":1,\"decisions\":\"남은 팀원이 정리\"}", 200);
        assertThat(updated.get("authorId").asText()).isEqualTo(leaderId);
        assertThat(updated.get("version").asLong()).isEqualTo(2);
        assertThat(member.request("DELETE", path + "?expectedVersion=1", null, 409).get("code").asText())
                .isEqualTo("MEETING_MINUTE_VERSION_CONFLICT");
        member.request("DELETE", path + "?expectedVersion=2", null, 204);
        member.request("GET", path, null, 404);
        assertThat(member.request("GET", collection, null, 200)).isEmpty();
    }

    private class Browser {
        private final HttpClient client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        private String token;

        JsonNode login(String code) throws Exception {
            token = request("GET", "/api/auth/csrf", null, 200).get("token").asText();
            JsonNode user = request("POST", "/api/auth/google", "{\"code\":\"" + code + "\"}", 200);
            token = request("GET", "/api/auth/csrf", null, 200).get("token").asText();
            return user;
        }

        JsonNode request(String method, String path, String body, int expectedStatus) throws Exception {
            return raw(method, path, body, true, expectedStatus);
        }

        JsonNode raw(String method, String path, String body, boolean includeCsrf, int expectedStatus) throws Exception {
            var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(20));
            if (includeCsrf && !method.equals("GET")) builder.header("X-CSRF-TOKEN", token);
            if (body != null) builder.header("Content-Type", "application/json");
            var publisher = body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
            var response = client.send(builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertThat(response.statusCode()).as(method + " " + path + ": " + response.body()).isEqualTo(expectedStatus);
            if (expectedStatus == 204) assertThat(response.body()).isEmpty();
            return response.body().isEmpty() ? null : jsonMapper.readTree(response.body());
        }
    }
}
