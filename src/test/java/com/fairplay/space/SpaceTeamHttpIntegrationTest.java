package com.fairplay.space;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.support.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map.Entry;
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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SpaceTeamHttpIntegrationTest extends PostgresIntegrationTest {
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

    @Test
    @DisplayName("실제 HTTP 서버에서 세션·CSRF로 스페이스 참여와 팀 신청·승인 및 신규 조회를 연동한다")
    void runsSpaceTeamFlowOverHttp() throws Exception {
        when(google.authenticate("leader-code")).thenReturn(new GoogleIdentity("leader", "leader@example.com", "리더"));
        when(google.authenticate("applicant-code")).thenReturn(new GoogleIdentity("applicant", "applicant@example.com", "신청자"));
        Browser leader = new Browser();
        Browser applicant = new Browser();
        leader.login("leader-code");
        JsonNode applicantUser = applicant.login("applicant-code");

        JsonNode space = leader.request("POST", "/api/spaces", """
                {"name":"HTTP 공간","startAt":"2026-11-01T00:00:00Z","endAt":"2026-12-01T00:00:00Z"}
                """, 201);
        assertThat(space.properties()).extracting(Entry::getKey).containsExactlyInAnyOrder(
                "id", "name", "description", "startAt", "endAt", "teamBuildingOpensAt",
                "teamBuildingClosesAt", "teamBuildingStatus", "membershipLockedAt", "version",
                "createdAt", "updatedAt", "myRole");
        assertThat(space.get("myRole").asText()).isEqualTo("MANAGER");
        String spaceId = space.get("id").asText();
        assertThat(space.get("status")).isNull();
        assertThat(space.get("teamBuildingOpensAt").isNull()).isTrue();
        assertThat(space.get("teamBuildingClosesAt").isNull()).isTrue();
        assertThat(space.get("teamBuildingStatus").asText()).isEqualTo("NOT_CONFIGURED");
        JsonNode code = leader.request("POST", "/api/spaces/" + spaceId + "/join-code",
                "{\"expirationMinutes\":60}", 201);
        assertThat(leader.request("GET", "/api/spaces/" + spaceId + "/join-code", null, 200)).isEqualTo(code);
        JsonNode membership = applicant.request("POST", "/api/spaces/join",
                "{\"code\":\"" + code.get("code").asText() + "\"}", 200);
        assertThat(membership.get("myRole").asText()).isEqualTo("USER");
        assertThat(membership.get("id").asText()).isEqualTo(spaceId);
        assertThat(membership.properties()).extracting(Entry::getKey)
                .containsExactlyInAnyOrderElementsOf(space.properties().stream().map(Entry::getKey).toList());
        assertThat(applicant.request("GET", "/api/spaces/" + spaceId, null, 200).get("myRole").asText()).isEqualTo("USER");
        assertThat(applicant.request("GET", "/api/spaces", null, 200).get(0).get("name").asText()).isEqualTo("HTTP 공간");

        assertThat(leader.request("POST", "/api/spaces/" + spaceId + "/teams", "{\"name\":\"HTTP 팀\"}", 409)
                .get("code").asText()).isEqualTo("TEAM_BUILDING_NOT_CONFIGURED");
        applicant.request("PATCH", "/api/spaces/" + spaceId + "/team-building-period", """
                {"teamBuildingOpensAt":"2026-10-02T00:00:00Z",
                 "teamBuildingClosesAt":"2026-10-04T00:00:00Z","expectedVersion":0}
                """, 403);
        JsonNode configured = leader.request("PATCH", "/api/spaces/" + spaceId + "/team-building-period", """
                {"teamBuildingOpensAt":"2026-10-02T00:00:00Z",
                 "teamBuildingClosesAt":"2026-10-04T00:00:00Z","expectedVersion":0}
                """, 200);
        assertThat(configured.get("teamBuildingStatus").asText()).isEqualTo("OPEN");
        assertThat(configured.properties()).extracting(Entry::getKey)
                .containsExactlyInAnyOrderElementsOf(space.properties().stream().map(Entry::getKey).toList());
        assertThat(configured.get("myRole").asText()).isEqualTo("MANAGER");
        assertThat(configured.get("version").asLong()).isEqualTo(1);
        JsonNode team = leader.request("POST", "/api/spaces/" + spaceId + "/teams", "{\"name\":\"HTTP 팀\"}", 201);
        assertThat(team.properties()).extracting(Entry::getKey).containsExactlyInAnyOrder(
                "id", "spaceId", "name", "leaderId", "deputyId", "createdAt", "myMembershipStatus",
                "approvedMemberCount", "teamBuildingStatus", "canApply", "canCreateTask");
        assertThat(team.get("myMembershipStatus").asText()).isEqualTo("APPROVED");
        assertThat(team.get("approvedMemberCount").asInt()).isEqualTo(1);
        assertThat(team.get("canCreateTask").asBoolean()).isFalse();
        String teamId = team.get("id").asText();
        JsonNode application = applicant.request("POST", "/api/teams/" + teamId + "/applications", "{}", 201);
        assertThat(application.properties()).extracting(Entry::getKey).containsExactlyInAnyOrder(
                "id", "teamId", "userId", "status", "requestedAt", "decidedAt", "name", "canApprove");
        assertThat(application.get("canApprove").asBoolean()).isFalse();
        JsonNode listedApplication = leader.request("GET", "/api/teams/" + teamId + "/applications", null, 200).get(0);
        assertThat(listedApplication.properties()).extracting(Entry::getKey)
                .containsExactlyInAnyOrderElementsOf(application.properties().stream().map(Entry::getKey).toList());
        assertThat(listedApplication.get("canApprove").asBoolean()).isTrue();
        applicant.request("GET", "/api/teams/" + teamId + "/members", null, 403);
        JsonNode decided = leader.request("PATCH", "/api/team-applications/" + application.get("id").asText(), "{\"status\":\"APPROVED\"}", 200);
        assertThat(decided.properties()).extracting(Entry::getKey)
                .containsExactlyInAnyOrderElementsOf(application.properties().stream().map(Entry::getKey).toList());
        assertThat(decided.get("canApprove").asBoolean()).isFalse();
        JsonNode deputy = leader.request("PATCH", "/api/teams/" + teamId + "/deputy",
                "{\"userId\":\"" + applicantUser.get("id").asText() + "\"}", 200);
        assertThat(applicant.request("GET", "/api/teams/" + teamId + "/members", null, 200).size()).isEqualTo(2);
        JsonNode detail = applicant.request("GET", "/api/teams/" + teamId, null, 200);
        assertThat(deputy.properties()).extracting(Entry::getKey)
                .containsExactlyInAnyOrderElementsOf(team.properties().stream().map(Entry::getKey).toList());
        assertThat(detail.properties()).extracting(Entry::getKey)
                .containsExactlyInAnyOrderElementsOf(team.properties().stream().map(Entry::getKey).toList());
        assertThat(deputy.get("deputyId")).isEqualTo(applicantUser.get("id"));
        assertThat(detail.get("canCreateTask").asBoolean()).isTrue();
        assertThat(detail.get("approvedMemberCount").asInt()).isEqualTo(2);

        JsonNode updated = leader.request("PATCH", "/api/spaces/" + spaceId + "/team-building-period", """
                {"teamBuildingOpensAt":"2026-10-02T00:00:00Z",
                 "teamBuildingClosesAt":"2026-10-05T00:00:00Z","expectedVersion":1}
                """, 200);
        assertThat(updated.get("version").asLong()).isEqualTo(2);
        JsonNode rotated = leader.request("POST", "/api/spaces/" + spaceId + "/join-code",
                "{\"expirationMinutes\":30}", 201);
        assertThat(rotated.get("code")).isNotEqualTo(code.get("code"));
        leader.request("POST", "/api/spaces/" + spaceId + "/join-code/revoke", "{}", 204);
        leader.request("GET", "/api/spaces/" + spaceId + "/join-code", null, 404);

        applicant.request("POST", "/api/auth/logout", "{}", 204);
        applicant.request("GET", "/api/teams/" + teamId, null, 401);
        leader.request("POST", "/api/auth/logout", "{}", 204);
    }

    private class Browser {
        private final HttpClient client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5)).build();
        private String token;

        JsonNode login(String code) throws Exception {
            refreshCsrf();
            JsonNode user = request("POST", "/api/auth/google", "{\"code\":\"" + code + "\"}", 200);
            refreshCsrf();
            return user;
        }

        void refreshCsrf() throws Exception {
            token = request("GET", "/api/auth/csrf", null, 200).get("token").asText();
        }

        JsonNode request(String method, String path, String body, int expectedStatus) throws Exception {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .timeout(Duration.ofSeconds(10));
            if (body != null) {
                request.header("Content-Type", "application/json").header("X-CSRF-TOKEN", token)
                        .method(method, HttpRequest.BodyPublishers.ofString(body));
            } else {
                request.GET();
            }
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(method + " " + path).isEqualTo(expectedStatus);
            return response.body().isBlank() ? null : mapper.readTree(response.body());
        }
    }
}
