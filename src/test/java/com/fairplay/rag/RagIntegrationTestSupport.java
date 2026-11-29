package com.fairplay.rag;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.*;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.service.RagIndexWorker;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

@SpringBootTest(properties = {"app.rag.enabled=true", "app.rag.openai-api-key=test-key"})
@AutoConfigureMockMvc
// 각 테스트 클래스의 임시 저장 경로를 다음 클래스의 캐시된 컨텍스트가 재사용하지 않게 한다.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
abstract class RagIntegrationTestSupport extends PostgresIntegrationTest {
    @TempDir static Path storageRoot;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.deliverables.storage-root", storageRoot::toString);
    }

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired RagIndexWorker ragIndexWorker;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired RagProperties ragProperties;
    @MockitoBean OpenAiRagClient openAiRagClient;
    @MockitoBean Clock clock;
    AtomicReference<Instant> instant = new AtomicReference<>(Instant.parse("2026-10-23T03:00:00Z"));
    UUID manager, leader, member, colleague, pending;
    long teamId, spaceId;
    static final String TEXT = "전체 행사 예산은 30만 원입니다.";
    static final String ANSWER =
            """
            {"answers":[{"answer":"전체 행사 예산은 30만 원입니다.",
            "references":[{"sourceId":"S1","quote":"전체 행사 예산은 30만 원입니다."}]}],"unanswered":[]}
            """;
    static final String UNKNOWN = "{\"answers\":[],\"unanswered\":[\"요청한 정보를 확인할 수 없습니다.\"]}";

    @BeforeEach
    void prepare() {
        when(clock.instant()).thenAnswer(call -> instant.get());
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        ragProperties.setEnabled(true);
        ragProperties.setOpenaiApiKey("test-key");
        manager = user();
        leader = user();
        member = user();
        colleague = user();
        pending = user();
        var space =
                spaceService.createSpace(manager, "RAG 계약", null, now().minusDays(1), now().plusDays(30));
        spaceId = space.getId();
        spaceService.updateTeamBuildingPeriod(
                manager, spaceId, now().minusHours(1), now().plusDays(1), space.getVersion());
        for (UUID id : List.of(leader, member, colleague, pending))
            spaceMembershipRepository.save(new SpaceMembership(spaceId, id, SpaceMemberRole.USER));
        teamId = teamService.createTeam(leader, spaceId, "자료 팀").id();
        for (UUID id : List.of(member, colleague))
            teamApplicationService.decideApplication(
                    leader, teamApplicationService.apply(id, teamId).getId(), TeamMembershipStatus.APPROVED);
        teamApplicationService.apply(pending, teamId);
        when(openAiRagClient.embed(anyList(), any())).thenAnswer(call -> vectors(call.getArgument(0)));
        when(openAiRagClient.answer(anyString(), any())).thenReturn(ANSWER);
        when(openAiRagClient.rerank(anyString(), anyString(), anyString(), any())).thenAnswer(call -> {
            var groups = jsonMapper.readTree((String) call.getArgument(2)).path("groups");
            var ids = groups.properties().stream().limit(5).map(Map.Entry::getKey).toList();
            return jsonMapper.writeValueAsString(Map.of("groupIds", ids));
        });
    }

    DeliverableResponse uploadPdf(String... pageContents) throws Exception {
        try (var document = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            for (String content : pageContents) {
                var page = new PDPage();
                document.addPage(page);
                if (content.isEmpty()) continue;
                try (var stream = new PDPageContentStream(document, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    stream.newLineAtOffset(20, 700);
                    stream.showText(content);
                    stream.endText();
                }
            }
            document.save(bytes);
            return deliverableCommandService.createFileDeliverable(leader, teamId, new UploadDeliverableRequest(null, "PDF 자료", null),
                    new MockMultipartFile("file", "notes.PDF", "application/pdf", bytes.toByteArray()));
        }
    }

    DeliverableResponse text(String content) {
        return deliverableCommandService.createTextDeliverable(
                leader,
                teamId,
                new CreateDeliverableRequest(
                        null, "팀 자료", null, content));
    }

    JsonNode modelSources(String body) {
        JsonNode input = jsonMapper.readTree(body);
        JsonNode sources = input.path("sources");
        for (var entry : sources.properties()) {
            ObjectNode source = (ObjectNode) entry.getValue();
            source.set("content", input.path("groups")
                    .path(source.path("groupId").asString()).path("content"));
        }
        return sources;
    }

    void answerUsingQuote(String quote, String answer) {
        doAnswer(
                        call -> {
                            var sources =
                                    modelSources(call.getArgument(0));
                            for (var entry : sources.properties())
                                if (entry.getValue().path("content").asString().contains(quote))
                                    return answer.replace("S1", entry.getKey());
                            throw new AssertionError("등록한 원문 구절이 전달되지 않음");
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
    }

    void ready() {
        for (int count = 0; count < 100 && ragIndexWorker.processOne(); count++) {}
    }

    List<float[]> vectors(List<String> texts) {
        return texts.stream().map(text -> vector(1)).toList();
    }

    float[] vector(float value) {
        float[] vector = new float[512];
        vector[0] = value;
        return vector;
    }

    ResultActions ask(UUID userId) throws Exception {
        return ask(userId, "예산?");
    }

    ResultActions ask(UUID userId, String question)
            throws Exception {
        return mockMvc.perform(
                post(questionPath())
                        .with(as(userId))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", question))));
    }

    String groundedAnswer(String quote, String answer) {
        return jsonMapper.writeValueAsString(
                Map.of(
                        "answers",
                        List.of(
                                Map.of(
                                        "answer",
                                        answer,
                                        "references",
                                        List.of(Map.of("sourceId", "S1", "quote", quote)))),
                        "unanswered",
                        List.of()));
    }

    String questionPath() {
        return "/api/teams/" + teamId + "/rag/questions";
    }

    String statusPath() {
        return "/api/teams/" + teamId + "/rag/index-status";
    }

    RequestPostProcessor as(UUID userId) {
        return authentication(
                new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of()));
    }

    UUID user() {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", "팀원")).id();
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(instant.get(), ZoneOffset.ofHours(9));
    }

    void advance(long seconds) {
        instant.updateAndGet(value -> value.plusSeconds(seconds));
    }
}
