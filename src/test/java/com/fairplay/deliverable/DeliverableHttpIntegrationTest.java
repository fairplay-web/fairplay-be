package com.fairplay.deliverable;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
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
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
class DeliverableHttpIntegrationTest extends PostgresIntegrationTest {
    private static final Path ROOT = temp();
    @DynamicPropertySource static void storage(DynamicPropertyRegistry r) { r.add("app.deliverables.storage-root", () -> ROOT.toString()); }
    @TestConfiguration static class FixedTime {
        @Bean @Primary Clock testClock() { return Clock.fixed(Instant.parse("2026-10-03T12:00:00Z"), ZoneOffset.UTC); }
    }
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired FileCleanupService cleanup;
    @MockitoBean GoogleOAuthClient google;

    @Test @DisplayName("실제 HTTP 세션·CSRF로 산출물6개 API와 작업 상세·삭제 연동을 확인한다")
    void fullFlow() throws Exception {
        var f = fixture(); var member = f.member; var leader = f.leader;
        String task = member.json("POST", "/api/teams/"+f.team+"/tasks", """
                {"title":"작업","description":"설명","weight":3,"dueAt":"2026-10-10T00:00:00Z",
                 "assignees":[{"userId":"%s","allocationPercent":100}],"completionReviewerId":"%s"}
                """.formatted(f.memberId, f.leaderId), 201).get("id").asText();
        String text = member.json("POST", "/api/teams/"+f.team+"/deliverables", """
                {"taskId":%s,"title":"설계","description":"설명","category":"DESIGN","type":"TEXT","text":"정책"}
                """.formatted(task), 201).get("id").asText();
        member.json("PATCH", "/api/deliverables/"+text, "{\"expectedVersion\":0,\"description\":null}", 200);
        JsonNode file = member.multipart("POST", "/api/teams/"+f.team+"/deliverables/files", List.of(
                part("title", null, "text/plain", "보고서"), part("category", null, "text/plain", "DEVELOPMENT"),
                part("taskId", null, "text/plain", task), part("file", "결과.md", "application/octet-stream", "# 결과")), 201);
        String id = file.get("id").asText();
        assertThat(file.get("file").get("contentType").asText()).isEqualTo("text/markdown");
        member.multipart("PATCH", "/api/deliverables/"+id, List.of(
                part("metadata", null, "application/json", "{\"expectedVersion\":0,\"title\":\"교체\"}"),
                part("file", "새결과.txt", "text/plain", "교체 원본")), 200);
        var download = member.raw("GET", "/api/deliverables/"+id+"/file", null, null, true, 200);
        assertThat(new String(download.body(), StandardCharsets.UTF_8)).isEqualTo("교체 원본");
        assertThat(download.headers().firstValue("Content-Disposition").orElseThrow()).contains("attachment", "filename*");
        assertThat(download.headers().firstValue("X-Content-Type-Options").orElseThrow()).isEqualTo("nosniff");
        assertThat(leader.json("GET", "/api/teams/"+f.team+"/deliverables?taskId="+task, null, 200)).hasSize(2);
        var detail = member.json("GET", "/api/tasks/"+task, null, 200);
        assertThat(detail.get("deliverableSummary")).hasSize(2); assertThat(detail.get("task").get("version").asLong()).isEqualTo(4);
        member.json("DELETE", "/api/deliverables/"+id+"?expectedVersion=1", null, 204);
        member.json("GET", "/api/deliverables/"+id+"/file", null, 404);
        leader.json("DELETE", "/api/tasks/"+task+"?expectedVersion=5", null, 204);
        assertThat(member.json("GET", "/api/teams/"+f.team+"/deliverables", null, 200)).isEmpty();
        cleanup.processDueFileCleanupJobs();
        try(var paths=Files.list(ROOT.resolve("originals"))) { assertThat(paths.toList()).isEmpty(); }
    }

    @Test @DisplayName("실제 multipart10 MiB 경계·12 MiB 요청 한도·누락·잘못된 JSON·CSRF를 공통 오류로 응답한다")
    void transportErrorsAndLimits() throws Exception {
        var f = fixture(); String path = "/api/teams/"+f.team+"/deliverables/files";
        byte[] bytes = new byte[10485760]; java.util.Arrays.fill(bytes, (byte)'a');
        JsonNode file = f.member.multipart("POST", path, List.of(part("title", null, "text/plain", "큰 파일"),
                part("category", null, "text/plain", "OTHER"), new Part("file", "big.txt", "text/plain", bytes)), 201);
        assertThat(file.get("file").get("sizeBytes").asLong()).isEqualTo(10485760);
        assertThat(f.member.multipart("POST", path, List.of(part("title", null, "text/plain", "초과"),
                part("category", null, "text/plain", "OTHER"), new Part("file", "big.txt", "text/plain", new byte[10485761])), 413)
                .get("code").asText()).isEqualTo("FILE_TOO_LARGE");
        assertThat(f.member.multipart("POST", path, List.of(new Part("file", "big.txt", "text/plain", new byte[12582913])), 413)
                .get("code").asText()).isEqualTo("FILE_TOO_LARGE");
        assertThat(f.member.multipart("POST", path, List.of(part("title", null, "text/plain", "누락"), part("category", null, "text/plain", "OTHER")), 400)
                .get("code").asText()).isEqualTo("INVALID_REQUEST");
        String id = file.get("id").asText();
        assertThat(f.member.multipart("PATCH", "/api/deliverables/"+id, List.of(part("metadata", null, "application/json", "{broken}"),
                part("file", "new.txt", "text/plain", "새 파일")), 400).get("code").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(f.member.multipart("POST", path, List.of(part("title", null, "text/plain", "두 파일"),
                part("category", null, "text/plain", "OTHER"),part("file", "a.txt", "text/plain", "a"),part("file", "b.txt", "text/plain", "b")), 400)
                .get("code").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(f.member.multipart("PATCH", "/api/deliverables/"+id, List.of(part("metadata", null, "application/json", "{\"expectedVersion\":0}"),
                part("file", "a.txt", "text/plain", "a"),part("title", null, "text/plain", "혼합")), 400).get("code").asText()).isEqualTo("INVALID_REQUEST");
        f.member.raw("DELETE", "/api/deliverables/"+id+"?expectedVersion=0", null, null, false, 403);
        f.member.raw("POST", path, "multipart/form-data", "broken".getBytes(), true, 400);
        f.member.json("DELETE", "/api/deliverables/"+id+"?expectedVersion=0", null, 204); cleanup.processDueFileCleanupJobs();
    }

    @Test @DisplayName("HWP·HWPX 업로드와 교체는 거절하고 기존 산출물 원본·버전을 유지한다")
    void rejectsUnsupportedOriginalFormats() throws Exception {
        var fixture = fixture();
        String uploadPath = "/api/teams/" + fixture.team + "/deliverables/files";
        JsonNode original = fixture.member.multipart("POST", uploadPath, List.of(
                part("title", null, "text/plain", "보고서"), part("category", null, "text/plain", "OTHER"),
                part("file", "report.txt", "text/plain", "기존 원본")), 201);
        String deliverableId = original.get("id").asText();
        List<Part> unsupportedFiles = List.of(
                new Part("file", "report.hwp", "application/x-hwp",
                        new byte[]{(byte)0xd0,(byte)0xcf,0x11,(byte)0xe0,(byte)0xa1,(byte)0xb1,0x1a,(byte)0xe1,1}),
                new Part("file", "report.hwpx", "application/hwp+zip", new byte[]{'P','K',3,4,1}));

        for (Part unsupportedFile : unsupportedFiles) {
            assertThat(fixture.member.multipart("POST", uploadPath, List.of(
                    part("title", null, "text/plain", "새 보고서"), part("category", null, "text/plain", "OTHER"),
                    unsupportedFile), 400).get("code").asText()).isEqualTo("INVALID_DELIVERABLE_FILE");
            assertThat(fixture.member.multipart("PATCH", "/api/deliverables/" + deliverableId, List.of(
                    part("metadata", null, "application/json", "{\"expectedVersion\":0,\"title\":\"교체 보고서\"}"),
                    unsupportedFile), 400).get("code").asText()).isEqualTo("INVALID_DELIVERABLE_FILE");
        }

        JsonNode remaining = fixture.member.json("GET", "/api/teams/" + fixture.team + "/deliverables", null, 200);
        assertThat(remaining).hasSize(1);
        assertThat(remaining.get(0).get("title").asText()).isEqualTo("보고서");
        assertThat(remaining.get(0).get("version").asLong()).isZero();
        assertThat(new String(fixture.member.raw("GET", "/api/deliverables/" + deliverableId + "/file",
                null, null, true, 200).body(), StandardCharsets.UTF_8)).isEqualTo("기존 원본");
    }

    @ParameterizedTest
    @CsvSource({"doc,application/msword", "docx,application/vnd.openxmlformats-officedocument.wordprocessingml.document"})
    @DisplayName("워드 원본 업로드·교체·다운로드는 서버 MIME과 원본을 유지하고 잘못된 시그니처를 거절한다")
    void supportsWordOriginals(String extension, String contentType) throws Exception {
        var fixture = fixture();
        String uploadPath = "/api/teams/" + fixture.team + "/deliverables/files";
        byte[] originalBytes = extension.equals("doc")
                ? new byte[]{(byte)0xd0,(byte)0xcf,0x11,(byte)0xe0,(byte)0xa1,(byte)0xb1,0x1a,(byte)0xe1,1}
                : new byte[]{'P','K',3,4,1};
        JsonNode uploaded = fixture.member.multipart("POST", uploadPath, List.of(
                part("title", null, "text/plain", "워드 보고서"), part("category", null, "text/plain", "OTHER"),
                new Part("file", "report." + extension, "application/octet-stream", originalBytes)), 201);
        String deliverableId = uploaded.get("id").asText();
        assertThat(uploaded.get("file").get("contentType").asText()).isEqualTo(contentType);
        assertThat(fixture.member.raw("GET", "/api/deliverables/" + deliverableId + "/file",
                null, null, true, 200).body()).isEqualTo(originalBytes);

        byte[] replacementBytes = originalBytes.clone();
        replacementBytes[replacementBytes.length - 1] = 2;
        JsonNode replaced = fixture.member.multipart("PATCH", "/api/deliverables/" + deliverableId, List.of(
                part("metadata", null, "application/json", "{\"expectedVersion\":0,\"title\":\"보완 보고서\"}"),
                new Part("file", "revised." + extension.toUpperCase(Locale.ROOT), "text/plain", replacementBytes)), 200);
        assertThat(replaced.get("version").asLong()).isEqualTo(1);
        assertThat(replaced.get("file").get("contentType").asText()).isEqualTo(contentType);

        Part invalidFile = new Part("file", "invalid." + extension, contentType, new byte[]{1,2,3});
        assertThat(fixture.member.multipart("POST", uploadPath, List.of(
                part("title", null, "text/plain", "새 보고서"), part("category", null, "text/plain", "OTHER"),
                invalidFile), 400).get("code").asText()).isEqualTo("INVALID_DELIVERABLE_FILE");
        assertThat(fixture.member.multipart("PATCH", "/api/deliverables/" + deliverableId, List.of(
                part("metadata", null, "application/json", "{\"expectedVersion\":1,\"title\":\"잘못된 교체\"}"),
                invalidFile), 400).get("code").asText()).isEqualTo("INVALID_DELIVERABLE_FILE");
        JsonNode remaining = fixture.member.json("GET", "/api/teams/" + fixture.team + "/deliverables", null, 200);
        assertThat(remaining).hasSize(1);
        assertThat(remaining.get(0).get("version").asLong()).isEqualTo(1);
        assertThat(remaining.get(0).get("title").asText()).isEqualTo("보완 보고서");
        assertThat(fixture.member.raw("GET", "/api/deliverables/" + deliverableId + "/file",
                null, null, true, 200).body()).isEqualTo(replacementBytes);
    }

    @BeforeEach void clearStoredFiles() throws Exception {
        if (Files.exists(ROOT.resolve("originals"))) {
            try(var paths=Files.list(ROOT.resolve("originals"))) { for(Path p:paths.toList()) Files.deleteIfExists(p); }
        }
    }

    private Fixture fixture() throws Exception {
        when(google.authenticate("leader-code")).thenReturn(new GoogleIdentity("leader", "leader@example.com", "리더"));
        when(google.authenticate("member-code")).thenReturn(new GoogleIdentity("member", "member@example.com", "팀원"));
        Browser leader = new Browser(), member = new Browser();
        String leaderId = leader.login("leader-code").get("id").asText(), memberId = member.login("member-code").get("id").asText();
        String space = leader.json("POST", "/api/spaces", "{\"name\":\"공간\",\"startAt\":\"2026-11-01T00:00:00Z\",\"endAt\":\"2026-12-01T00:00:00Z\"}", 201).get("id").asText();
        leader.json("PATCH", "/api/spaces/"+space+"/team-building-period", "{\"teamBuildingOpensAt\":\"2026-10-02T00:00:00Z\",\"teamBuildingClosesAt\":\"2026-10-04T00:00:00Z\",\"expectedVersion\":0}", 200);
        String code = leader.json("POST", "/api/spaces/"+space+"/join-code", "{\"expirationMinutes\":60}", 201).get("code").asText();
        member.json("POST", "/api/spaces/join", "{\"code\":\""+code+"\"}", 200);
        String team = leader.json("POST", "/api/spaces/"+space+"/teams", "{\"name\":\"팀\"}", 201).get("id").asText();
        String application = member.json("POST", "/api/teams/"+team+"/applications", "{}", 201).get("id").asText();
        leader.json("PATCH", "/api/team-applications/"+application, "{\"status\":\"APPROVED\"}", 200);
        return new Fixture(leader, member, leaderId, memberId, team);
    }
    private Part part(String name, String filename, String type, String content) { return new Part(name, filename, type, content.getBytes(StandardCharsets.UTF_8)); }
    private record Part(String name, String filename, String type, byte[] bytes) {}
    private record Fixture(Browser leader, Browser member, String leaderId, String memberId, String team) {}
    private class Browser {
        private final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        private String token;
        JsonNode login(String code) throws Exception {
            token = json("GET", "/api/auth/csrf", null, 200).get("token").asText();
            JsonNode user = json("POST", "/api/auth/google", "{\"code\":\""+code+"\"}", 200);
            token = json("GET", "/api/auth/csrf", null, 200).get("token").asText(); return user;
        }
        JsonNode json(String method, String path, String body, int status) throws Exception {
            var result = raw(method, path, body == null ? null : "application/json", body == null ? null : body.getBytes(StandardCharsets.UTF_8), true, status);
            return result.body().length == 0 ? null : mapper.readTree(result.body());
        }
        JsonNode multipart(String method, String path, List<Part> parts, int status) throws Exception {
            String boundary = "FairplayBoundary"; var out = new ByteArrayOutputStream();
            for (Part p : parts) {
                out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+p.name+"\""+(p.filename == null ? "" : "; filename=\""+p.filename+"\"")+"\r\nContent-Type: "+p.type+"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(p.bytes); out.write("\r\n".getBytes());
            }
            out.write(("--"+boundary+"--\r\n").getBytes());
            return mapper.readTree(raw(method, path, "multipart/form-data; boundary="+boundary, out.toByteArray(), true, status).body());
        }
        HttpResponse<byte[]> raw(String method, String path, String type, byte[] body, boolean csrf, int status) throws Exception {
            var builder = HttpRequest.newBuilder(URI.create("http://localhost:"+port+path)).timeout(Duration.ofSeconds(20));
            if (csrf && !method.equals("GET")) builder.header("X-CSRF-TOKEN", token);
            if (type != null) builder.header("Content-Type", type);
            var response = client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
            assertThat(response.statusCode()).as(method+" "+path+": "+new String(response.body(), StandardCharsets.UTF_8)).isEqualTo(status); return response;
        }
    }
    private static Path temp() { try { return Files.createTempDirectory("fairplay-deliverable-http-"); } catch (Exception e) { throw new IllegalStateException(e); } }
    @AfterAll static void removeFiles() throws Exception { try(var paths=Files.walk(ROOT)) { for(Path p:paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); } }
}
