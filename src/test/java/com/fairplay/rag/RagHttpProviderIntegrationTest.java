package com.fairplay.rag;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.rag.service.RagIndexWorker;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamService;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SpringBootTest(properties = {"app.rag.enabled=true", "app.rag.openai-api-key=test-key"})
@AutoConfigureMockMvc
class RagHttpProviderIntegrationTest extends PostgresIntegrationTest {
    static final JsonMapper jsonMapper = JsonMapper.builder().build();
    static final HttpServer PROVIDER;
    static final ExecutorService HTTP = Executors.newCachedThreadPool();
    static final String CONTENT = "전체 행사 예산은 30만 원입니다.";
    static final List<String> embeddingInputs = Collections.synchronizedList(new ArrayList<>());

    static {
        try {
            PROVIDER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            PROVIDER.setExecutor(HTTP);
            PROVIDER.createContext(
                    "/v1/",
                    exchange -> {
                        var request = jsonMapper.readTree(exchange.getRequestBody());
                        Object response;
                        if (exchange.getRequestURI().getPath().endsWith("embeddings")) {
                            List<Map<String, Object>> data = new ArrayList<>();
                            for (int index = 0; index < request.path("input").size(); index++) {
                                embeddingInputs.add(request.path("input").get(index).asString());
                                var vector = new ArrayList<Float>(Collections.nCopies(512, 0f));
                                vector.set(0, 1f);
                                data.add(
                                        Map.of(
                                                "object",
                                                "embedding",
                                                "index",
                                                index,
                                                "embedding",
                                                vector));
                            }
                            Collections.reverse(data);
                            response =
                                    Map.of(
                                            "object",
                                            "list",
                                            "model",
                                            "text-embedding-3-small",
                                            "data",
                                            data,
                                            "usage",
                                            Map.of("prompt_tokens", 10, "total_tokens", 10));
                        } else {
                            JsonNode body =
                                    jsonMapper.readTree(
                                            request.path("messages")
                                                    .get(1)
                                                    .path("content")
                                                    .asText());
                            boolean answerable = !body.path("question").asText().contains("대관료");
                            String output =
                                    jsonMapper.writeValueAsString(
                                            Map.of(
                                                    "answers",
                                                    answerable
                                                            ? List.of(
                                                                    Map.of(
                                                                            "answer",
                                                                            CONTENT,
                                                                            "references",
                                                                            List.of(
                                                                                    Map.of(
                                                                                            "sourceId",
                                                                                            "S1",
                                                                                            "quote",
                                                                                            CONTENT))))
                                                            : List.of(),
                                                    "unanswered",
                                                    List.of()));
                            if (body.has("requestedCount")) {
                                output = jsonMapper.writeValueAsString(Map.of("groupIds",
                                        body.path("groups").properties().stream().limit(5)
                                                .map(Map.Entry::getKey).toList()));
                            }
                            if (body.has("history")) {
                                var resolution = new java.util.HashMap<String, Object>();
                                resolution.put("question", body.path("question").asString());
                                resolution.put("clarification", null);
                                output = jsonMapper.writeValueAsString(resolution);
                            }
                            response =
                                    Map.of(
                                            "id",
                                            "local-chat",
                                            "object",
                                            "chat.completion",
                                            "created",
                                            1,
                                            "model",
                                            "gpt-6-luna",
                                            "choices",
                                            List.of(
                                                    Map.of(
                                                            "index",
                                                            0,
                                                            "finish_reason",
                                                            "stop",
                                                            "message",
                                                            Map.of(
                                                                    "role",
                                                                    "assistant",
                                                                    "content",
                                                                    output))),
                                            "usage",
                                            Map.of(
                                                    "prompt_tokens",
                                                    10,
                                                    "completion_tokens",
                                                    10,
                                                    "total_tokens",
                                                    20));
                        }
                        byte[] bytes = jsonMapper.writeValueAsBytes(response);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, bytes.length);
                        try (var output = exchange.getResponseBody()) {
                            output.write(bytes);
                        }
                    });
            PROVIDER.start();
        } catch (Exception failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        registry.add(
                "app.rag.base-url",
                () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort() + "/v1");
    }

    @AfterAll
    static void stop() {
        PROVIDER.stop(0);
        HTTP.shutdownNow();
    }

    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired SpaceMembershipRepository memberships;
    @Autowired TeamService teams;
    @Autowired DeliverableService deliverables;
    @Autowired RagIndexWorker worker;
    @Autowired MockMvc mvc;

    @Test
    @DisplayName("산출물 등록부터 Spring AI 임베딩·검색·생성과 근거 없음까지 실제 HTTP 경로를 연결한다")
    void completePipelineWithLocalProvider() throws Exception {
        UUID manager = user(), leader = user(), member = user();
        LocalDateTime now = LocalDateTime.now();
        var space = spaces.createSpace(manager, "연결 검증", null, now.minusDays(1), now.plusDays(30));
        spaces.updateTeamBuildingPeriod(
                manager, space.getId(), now.minusHours(1), now.plusHours(1), space.getVersion());
        memberships.save(new SpaceMembership(space.getId(), leader, SpaceMemberRole.USER));
        memberships.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        long teamId = teams.createTeam(leader, space.getId(), "실제 연결").id();
        teams.decideApplication(
                leader, teams.apply(member, teamId).getId(), TeamMembershipStatus.APPROVED);
        var source =
                deliverables.create(
                        leader,
                        teamId,
                        new CreateDeliverableRequest(
                                null, "행사 예산 정책", null, CONTENT));
        assertThat(worker.processOne()).isTrue();
        assertThat(embeddingInputs)
                .anySatisfy(input -> assertThat(input).contains("행사 예산 정책", CONTENT));
        var authentication =
                new UsernamePasswordAuthenticationToken(member.toString(), null, List.of());
        mvc.perform(
                        get("/api/teams/{id}/rag/index-status", teamId)
                                .with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readyCount").value(1));
        mvc.perform(
                        post("/api/teams/{id}/rag/questions", teamId)
                                .with(authentication(authentication))
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"question\":\"예산은 얼마인가요?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answerable").value(true))
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].quote").value(CONTENT));
        mvc.perform(
                        post("/api/teams/{id}/rag/questions", teamId)
                                .with(authentication(authentication))
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"question\":\"대관료는 얼마인가요?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answerable").value(false))
                .andExpect(jsonPath("$.reason").value("NO_EVIDENCE"))
                .andExpect(jsonPath("$.references").isEmpty());
    }

    private UUID user() {
        String subject = UUID.randomUUID().toString();
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", "연결 검증 팀원")).id();
    }
}
