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
import com.fairplay.deliverable.service.DeliverableQueryService;
import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.dto.RagContentGroup;
import com.fairplay.rag.repository.RagSearchRepository;
import com.fairplay.rag.service.RagIndexService;
import com.fairplay.rag.service.RagDocumentReader;
import com.fairplay.rag.repository.RagChunkRepository;
import com.fairplay.rag.service.RagIndexWorker;
import com.fairplay.rag.service.RagKeywordIndexService;
import com.fairplay.rag.service.RagKoreanKeywords;
import com.fairplay.rag.service.RagPrompt;
import com.fairplay.rag.service.RagQuestionService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

@SpringBootTest(properties = {"app.rag.enabled=true", "app.rag.openai-api-key=test-key"})
@AutoConfigureMockMvc
class RagIntegrationTest extends PostgresIntegrationTest {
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
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired DeliverableQueryService deliverableQueryService;
    @Autowired RagIndexWorker ragIndexWorker;
    @Autowired RagIndexService ragIndexService;
    @Autowired RagQuestionService ragQuestionService;
    @Autowired RagSearchRepository ragSearchRepository;
    @Autowired RagPrompt ragPrompt;
    @Autowired RagKeywordIndexService ragKeywordIndexService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired RagProperties ragProperties;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @MockitoBean OpenAiRagClient openAiRagClient;
    @MockitoSpyBean RagChunkRepository ragChunkRepository;
    @MockitoSpyBean RagDocumentReader ragDocumentReader;
    @MockitoSpyBean(name = "ragIndexTimeoutScheduler") ThreadPoolTaskScheduler ragIndexTimeoutScheduler;
    @MockitoSpyBean RagKoreanKeywords ragKoreanKeywords;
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

    @Test
    @DisplayName("준비 자료가 없으면 모델과 무관하게 자료 없음으로 응답하고 비활성 상태도 조회한다")
    void noReadySourcesAndDisabledStatus() throws Exception {
        when(openAiRagClient.embed(anyList(), any())).thenThrow(new AssertionError("준비 자료가 없으면 호출 불가"));
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_READY_SOURCES"));
        ragProperties.setEnabled(false);
        ask(leader)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RAG_UNAVAILABLE"));
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
    }

    @Test
    @DisplayName("승인 팀원과 스페이스 관리자만 질문과 준비 상태를 조회한다")
    void permissionsAndHttpInputs() throws Exception {
        for (UUID id : List.of(pending, user())) {
            ask(id).andExpect(status().isForbidden());
            mockMvc.perform(get(statusPath()).with(as(id))).andExpect(status().isForbidden());
        }
        mockMvc.perform(get(statusPath())).andExpect(status().isUnauthorized());
        mockMvc.perform(
                        post(questionPath())
                                .with(as(leader))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"question\":\"예산\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        for (String body :
                List.of(
                        "{}",
                        "null",
                        "[]",
                        "{\"question\":2}",
                        "{\"question\":2.5}",
                        "{\"question\":true}",
                        "{\"question\":{}}",
                        "{\"question\":[]}",
                        "{\"question\":null}",
                        "{\"question\":\" \"}",
                        jsonMapper.writeValueAsString(Map.of("question", "가".repeat(1001))))) {
            mockMvc.perform(
                            post(questionPath())
                                    .with(as(leader))
                                    .with(csrf())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(
                        post(questionPath())
                                .with(as(leader))
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        jsonMapper.writeValueAsString(
                                                Map.of(
                                                        "question",
                                                        "  " + "가".repeat(1000) + "  "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_READY_SOURCES"));
        mockMvc.perform(get(statusPath()).with(as(leader)).param("page", "-1"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/teams/999999999/rag/index-status").with(as(leader)))
                .andExpect(status().isNotFound());
        teamMembershipRepository.save(
                new com.fairplay.team.entity.TeamMembership(
                        teamId, spaceId, manager, TeamMembershipStatus.APPROVED, now()));
        mockMvc.perform(get(statusPath()).with(as(manager))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("현재 원문의 청크를 근거로 응답하고 추가 요청 필드가 모델과 팀 범위를 바꾸지 않는다")
    void groundedAnswerAndServerOwnedSources() throws Exception {
        var source = text(TEXT);
        ready();
        mockMvc.perform(
                        post(questionPath())
                                .with(as(member))
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"question\":\"  전체 예산? "
                                                + " \",\"model\":\"other\",\"userId\":\"other\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answerable").value(true))
                .andExpect(jsonPath("$.reason").isEmpty())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].deliverableVersion").value(0))
                .andExpect(jsonPath("$.references[0].startLine").value(1))
                .andExpect(jsonPath("$.references[0].quote").value(TEXT));
    }

    @Test
    @DisplayName("준비 상태 집계와 페이지는 팀 전체 현재 자료를 기준으로 제공한다")
    void indexStatusPagination() throws Exception {
        text(TEXT);
        text("홍보비는 5만 원입니다.");
        deliverableCommandService.createFileDeliverable(
                leader,
                teamId,
                new UploadDeliverableRequest(null, "PowerPoint", null),
                new MockMultipartFile(
                        "file", "note.pptx", "application/octet-stream", new byte[]{'P', 'K', 3, 4}));
        ragIndexWorker.processOne();
        mockMvc.perform(get(statusPath()).with(as(member)).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readyCount").value(1))
                .andExpect(jsonPath("$.preparingCount").value(1))
                .andExpect(jsonPath("$.unsupportedCount").value(1))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].status").value("UNSUPPORTED"));
    }

    @Test
    @DisplayName("PDF 인용은 빈 페이지를 건너뛴 실제 페이지와 해당 버전의 추출 텍스트를 제공한다")
    void citesPdfPage() throws Exception {
        String quote = "The event budget is 300 dollars.";
        var source = uploadPdf("", quote);
        ready();
        answerUsingQuote(quote, groundedAnswer(quote, "행사 예산은 300달러입니다."));

        mockMvc.perform(post(questionPath()).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"행사 예산은 얼마야?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].pageNumber").value(2))
                .andExpect(jsonPath("$.references[0].startLine").value(1))
                .andExpect(jsonPath("$.references[0].quote").value(quote));

        String sourcePath = "/api/teams/" + teamId + "/rag/sources/" + source.id();
        mockMvc.perform(get(sourcePath).with(as(member)).param("expectedVersion", "0").param("pageNumber", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pageNumber").value(2))
                .andExpect(jsonPath("$.content").value(quote));
        mockMvc.perform(get(sourcePath).with(as(member)).param("expectedVersion", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pageNumber").value(2));
        mockMvc.perform(get(sourcePath).with(as(member)).param("expectedVersion", "0").param("pageNumber", "1"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_PAGE_NOT_FOUND"));
        mockMvc.perform(get(sourcePath).with(as(member)).param("expectedVersion", "1").param("pageNumber", "2"))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("텍스트가 없는 PDF는 검색 준비에 실패하고 원본 파일은 다운로드할 수 있다")
    void keepsPdfOriginalWhenNoTextCanBeIndexed() throws Exception {
        var source = uploadPdf("");
        ragIndexWorker.processOne();
        mockMvc.perform(get(statusPath()).with(as(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].failureCode").value("EMPTY_TEXT"));
        mockMvc.perform(get("/api/deliverables/" + source.id() + "/file").with(as(member)))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/pdf"));
    }

    private DeliverableResponse uploadPdf(String... pageContents) throws Exception {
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

    @Test
    @DisplayName("Word 제목·본문·표를 검색하고 같은 버전의 줄 범위로 인용을 확인한다")
    void citesDocxHeadingAndTable() throws Exception {
        String quote = "장소 | 학생회관 301호";
        DeliverableResponse source;
        try (var document = new XWPFDocument(); var bytes = new ByteArrayOutputStream()) {
            var heading = document.createParagraph();
            heading.setStyle("Heading1");
            heading.createRun().setText("행사 운영");
            document.createParagraph().createRun().setText("오리엔테이션은 오후에 진행합니다.");
            var table = document.createTable(1, 2);
            table.getRow(0).getCell(0).setText("장소");
            table.getRow(0).getCell(1).setText("학생회관 301호");
            document.write(bytes);
            source = deliverableCommandService.createFileDeliverable(leader, teamId, new UploadDeliverableRequest(null, "운영 계획", null),
                    new MockMultipartFile("file", "plan.DOCX", "application/octet-stream", bytes.toByteArray()));
        }

        ready();
        answerUsingQuote(quote, groundedAnswer(quote, "행사 장소는 학생회관 301호입니다."));
        ask(member, "행사 장소는 어디인가요?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].headingPath[0]").value("행사 운영"))
                .andExpect(jsonPath("$.references[0].startLine").value(1))
                .andExpect(jsonPath("$.references[0].endLine").value(5))
                .andExpect(jsonPath("$.references[0].pageNumber").isEmpty())
                .andExpect(jsonPath("$.references[0].quote").value(quote));
        String sourcePath = "/api/teams/" + teamId + "/rag/sources/" + source.id();
        mockMvc.perform(get(sourcePath).with(as(member)).param("expectedVersion", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("행사 운영\n\n오리엔테이션은 오후에 진행합니다.\n\n" + quote))
                .andExpect(jsonPath("$.pageNumber").isEmpty());
        mockMvc.perform(get(sourcePath).with(as(member)).param("expectedVersion", "0").param("pageNumber", "1"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(sourcePath).with(as(member)).param("expectedVersion", "1"))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("손상된 DOCX는 검색 준비만 실패하고 팀 자료에서 다운로드할 수 있다")
    void invalidDocxRemainsDownloadable() throws Exception {
        var source = deliverableCommandService.createFileDeliverable(leader, teamId, new UploadDeliverableRequest(null, "Word 자료", null),
                new MockMultipartFile("file", "invalid.docx", "application/octet-stream", new byte[]{'P', 'K', 3, 4}));
        ragIndexWorker.processOne();
        mockMvc.perform(get(statusPath()).with(as(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].failureCode").value("INVALID_TEXT"));
        mockMvc.perform(get("/api/deliverables/" + source.id() + "/file").with(as(member)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("MD 원문의 제목 경로와 정규화한 줄 범위를 출처에 제공한다")
    void markdownSourceLocation() throws Exception {
        var file =
                deliverableCommandService.createFileDeliverable(
                        leader,
                        teamId,
                        new UploadDeliverableRequest(null, "회의록", null),
                        new MockMultipartFile(
                                "file",
                                "note.md",
                                "text/markdown",
                                ("\uFEFF# 행사\r\n\r\n## 예산\r\n" + TEXT)
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ready();
        answerUsingQuote(TEXT, ANSWER);
        String response =
                mockMvc.perform(
                                post(questionPath())
                                        .with(as(leader))
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"question\":\"예산?\"}"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.references[0].deliverableId").value(file.id()))
                        .andExpect(jsonPath("$.references[0].headingPath[1]").value("예산"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var reference = jsonMapper.readTree(response).path("references").get(0);
        String[] lines = ("# 행사\n\n## 예산\n" + TEXT).split("\n", -1);
        assertThat(
                        String.join(
                                "\n",
                                Arrays.copyOfRange(
                                        lines,
                                        reference.path("startLine").asInt() - 1,
                                        reference.path("endLine").asInt())))
                .contains(reference.path("quote").asString());
    }

    @ParameterizedTest(name = "제목 = {0}")
    @ValueSource(strings = {"팀 자료", "수정된 제목"})
    @DisplayName("같은 제목이나 새 제목으로 수정하면 자료를 검색에서 제외하고 현재 버전을 다시 준비한다")
    void revisionInvalidatesImmediately(String title) throws Exception {
        // given
        var source = text(TEXT);
        ready();

        // when
        var update =
                jsonMapper.convertValue(
                        Map.of("expectedVersion", 0, "title", title),
                        UpdateDeliverableRequest.class);
        deliverableCommandService.update(leader, source.id(), update, null);

        // then
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_READY_SOURCES"));
        ready();
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableVersion").value(1));
    }

    @Test
    @DisplayName("연결 자료가 모두 삭제되면 파생 자료와 검색 가능 상태도 제거한다")
    void removalExcludesSources() throws Exception {
        var source = text(TEXT);
        ready();
        deliverableCommandService.delete(leader, source.id(), 0L);
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_READY_SOURCES"));
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    @DisplayName("모델이 근거를 찾지 못한 응답과 검색 결과가 없는 응답을 구분한다")
    void distinguishesNoEvidenceAndNoMatch() throws Exception {
        text(TEXT);
        ready();
        when(openAiRagClient.answer(anyString(), any())).thenReturn(UNKNOWN);
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_EVIDENCE"))
                .andExpect(jsonPath("$.references").isEmpty());
        when(openAiRagClient.embed(anyList(), any())).thenReturn(List.of(vector(-1)));
        ask(leader, "주차 요금은?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_RELEVANT_SOURCES"));
    }

    @Test
    @DisplayName("존재하지 않는 출처나 원문에 없는 인용과 누락된 응답은 실패로 처리한다")
    void rejectsInvalidAnswers() throws Exception {
        text(TEXT);
        ready();
        for (String bad :
                List.of(
                        ANSWER.replace("S1", "S9"),
                        ANSWER.replace("quote\":\"전체 행사 예산은 30만 원입니다.", "quote\":\"300만 원"),
                        "{}",
                        ANSWER + " {}",
                        ANSWER.replace("\"unanswered\":[]", "\"unanswered\":[123]"),
                        ANSWER.replace("\"answer\":\"전체 행사 예산은 30만 원입니다.\"", "\"answer\":123"))) {
            when(openAiRagClient.answer(anyString(), any())).thenReturn(bad);
            ask(leader)
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("RAG_INVALID_RESPONSE"));
            advance(60);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"담당자는 아직 정하지 않았다.", "실제 지급액을 기록한 자료는 없다.", "확정됐는지는 아직 확인하지 않았다."})
    @DisplayName("질문 대상의 명시된 상태는 본문에서 인용해 안내하고 한계 배열을 비워 둘 수 있다")
    void documentedStatusCanBeAnswered(String documentedStatus) throws Exception {
        var source = text(documentedStatus);
        ready();
        when(openAiRagClient.answer(anyString(), any()))
                .thenReturn(groundedAnswer(documentedStatus, documentedStatus));

        ask(member, "문서에는 어떤 상태로 기록되어 있어?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answerable").value(true))
                .andExpect(jsonPath("$.reason").isEmpty())
                .andExpect(jsonPath("$.answer").value(documentedStatus))
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].quote").value(documentedStatus))
                .andExpect(jsonPath("$.limitations").isEmpty());
    }

    @Test
    @DisplayName("확인한 값과 명시된 미정 상태를 본문에 함께 안내해도 같은 한계를 중복할 필요는 없다")
    void knownValueAndUndecidedStatusCanShareAnswer() throws Exception {
        String content = "행사 예산은 30만 원이다. 담당자는 아직 정하지 않았다.";
        text(content);
        ready();
        when(openAiRagClient.answer(anyString(), any()))
                .thenReturn(groundedAnswer(content, "행사 예산은 30만 원이고 담당자는 아직 미정입니다."));

        ask(member, "행사 예산과 담당자를 알려줘")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answerable").value(true))
                .andExpect(jsonPath("$.answer").value("행사 예산은 30만 원이고 담당자는 아직 미정입니다."))
                .andExpect(jsonPath("$.references.length()").value(1))
                .andExpect(jsonPath("$.limitations").isEmpty());
    }

    @Test
    @DisplayName("일부만 확인된 질문은 확인한 사실을 답하고 미확인 비교 범위를 별도로 제공한다")
    void partialAnswerPreservesKnownFacts() throws Exception {
        text(TEXT);
        ready();
        ObjectNode answer = (ObjectNode) jsonMapper.readTree(ANSWER);
        answer.set("unanswered", jsonMapper.valueToTree(List.of("다른 팀의 예산이 없어 두 팀을 비교할 수 없습니다.")));
        when(openAiRagClient.answer(anyString(), any())).thenReturn(jsonMapper.writeValueAsString(answer));

        ask(member, "이 팀과 다른 팀의 예산을 비교해 줘")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answerable").value(true))
                .andExpect(jsonPath("$.reason").isEmpty())
                .andExpect(jsonPath("$.answer").value(TEXT))
                .andExpect(jsonPath("$.references.length()").value(1))
                .andExpect(jsonPath("$.limitations[0]").value("다른 팀의 예산이 없어 두 팀을 비교할 수 없습니다."));
    }

    @Test
    @DisplayName("여러 확인 사실은 순서대로 답하고 공통으로 사용한 동일 인용은 한 번만 제공한다")
    void supportedPartsShareReference() throws Exception {
        text(TEXT);
        ready();
        var reference = Map.of("sourceId", "S1", "quote", TEXT);
        when(openAiRagClient.answer(anyString(), any()))
                .thenReturn(
                        jsonMapper.writeValueAsString(
                                Map.of(
                                        "answers",
                                                List.of(
                                                        Map.of(
                                                                "answer",
                                                                "전체 예산은 30만 원입니다.",
                                                                "references",
                                                                List.of(reference)),
                                                        Map.of(
                                                                "answer",
                                                                "이 금액은 행사 전체 예산입니다.",
                                                                "references",
                                                                List.of(reference))),
                                        "unanswered", List.of())));

        ask(member, "예산 금액과 적용 범위를 알려 줘")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("전체 예산은 30만 원입니다.\n\n이 금액은 행사 전체 예산입니다."))
                .andExpect(jsonPath("$.references.length()").value(1))
                .andExpect(jsonPath("$.limitations").isEmpty());
    }

    @Test
    @DisplayName("답변 항목 하나라도 인용이 없거나 잘못되면 일부만 버리지 않고 전체를 실패 처리한다")
    void invalidSupportedPartFailsEntireAnswer() throws Exception {
        text(TEXT);
        ready();
        for (var references :
                List.of(
                        List.of(),
                        List.of(Map.of("sourceId", "S9", "quote", TEXT)),
                        List.of(Map.of("sourceId", "S1", "quote", "원문에 없는 내용")),
                        List.of(
                                Map.of("sourceId", "S1", "quote", TEXT),
                                Map.of("sourceId", "S1", "quote", TEXT)))) {
            ObjectNode answer = (ObjectNode) jsonMapper.readTree(ANSWER);
            var parts = (ArrayNode) answer.path("answers");
            parts.add(
                    jsonMapper.valueToTree(
                            Map.of("answer", "추가 사실입니다.", "references", references)));
            when(openAiRagClient.answer(anyString(), any()))
                    .thenReturn(jsonMapper.writeValueAsString(answer));
            ask(member)
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("RAG_INVALID_RESPONSE"));
            advance(60);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {3998, 3999})
    @DisplayName("응답 본문의 길이는 답변 항목과 구분 줄을 합친 4000자 상한을 적용한다")
    void combinedAnswerLengthLimit(int textLength) throws Exception {
        text(TEXT);
        ready();
        var reference = Map.of("sourceId", "S1", "quote", TEXT);
        when(openAiRagClient.answer(anyString(), any()))
                .thenReturn(
                        jsonMapper.writeValueAsString(
                                Map.of(
                                        "answers",
                                                List.of(
                                                        Map.of(
                                                                "answer",
                                                                "가".repeat(2000),
                                                                "references",
                                                                List.of(reference)),
                                                        Map.of(
                                                                "answer",
                                                                "나".repeat(textLength - 2000),
                                                                "references",
                                                                List.of(reference))),
                                        "unanswered", List.of())));
        if (textLength == 3998) {
            String body =
                    ask(member)
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            assertThat(jsonMapper.readTree(body).path("answer").asString()).hasSize(4000);
        } else {
            ask(member)
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("RAG_INVALID_RESPONSE"));
        }
    }

    @Test
    @DisplayName("원문 인용의 줄바꿈을 보존한 응답만 허용한다")
    void quotedTextPreservesOriginalLineBreaks() throws Exception {
        String content = "설문은 익명으로 수집한다.\n이름·학번·전화번호는 받지 않는다.";
        var source = text(content);
        ready();
        when(openAiRagClient.answer(anyString(), any()))
                .thenReturn(groundedAnswer(content, "설문은 익명이며 이름·학번·전화번호를 받지 않습니다."));
        ask(member, "설문에서 개인정보를 받아?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].quote").value(content));

        when(openAiRagClient.answer(anyString(), any()))
                .thenReturn(groundedAnswer(content.replace('\n', ' '), "설문은 익명입니다."));
        ask(member, "설문에서 개인정보를 받아?")
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("RAG_INVALID_RESPONSE"));
    }

    @Test
    @DisplayName("인용하지 않은 동일 본문 출처가 생성 중 바뀌어도 답변 전체를 폐기한다")
    void rejectsChangedUncitedSource() throws Exception {
        text(TEXT);
        var second = text(TEXT);
        ready();
        when(openAiRagClient.answer(anyString(), any()))
                .thenAnswer(
                        call -> {
                            var update =
                                    jsonMapper.convertValue(
                                            Map.of("expectedVersion", 0, "text", "변경된 본문"),
                                            UpdateDeliverableRequest.class);
                            deliverableCommandService.update(leader, second.id(), update, null);
                            return ANSWER;
                        });
        ask(leader)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
    }

    @Test
    @DisplayName("생성 중 팀원 권한을 잃으면 답변을 반환하지 않는다")
    void rejectsLostMembership() throws Exception {
        text(TEXT);
        ready();
        when(openAiRagClient.answer(anyString(), any()))
                .thenAnswer(
                        call -> {
                            teamMembershipRepository.delete(
                                    teamMembershipRepository
                                            .findByTeamIdAndUserId(teamId, member)
                                            .orElseThrow());
                            return ANSWER;
                        });
        ask(member).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("늦게 완료된 이전 원문 준비는 수정된 자료를 준비 완료로 덮어쓰지 않는다")
    void lateIndexCompletionCannotRestoreOldVersion() throws Exception {
        var source = text(TEXT);
        when(openAiRagClient.embed(anyList(), any()))
                .thenAnswer(
                        call -> {
                            var update =
                                    jsonMapper.convertValue(
                                            Map.of("expectedVersion", 0, "text", TEXT + " 수정"),
                                            UpdateDeliverableRequest.class);
                            deliverableCommandService.update(leader, source.id(), update, null);
                            return vectors(call.getArgument(0));
                        });
        ragIndexWorker.processOne();
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].deliverableVersion").value(1))
                .andExpect(jsonPath("$.items[0].status").value("PREPARING"));
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        ready();
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableVersion").value(1));
    }

    @Test
    @DisplayName("인덱싱 기술 재시도는 제공자 지연과 최대 두 번을 준수한다")
    void transientIndexRetriesAreBounded() throws Exception {
        text(TEXT);
        when(openAiRagClient.embed(anyList(), any()))
                .thenThrow(
                        new RagProviderFailure(
                                RagProviderFailure.Kind.UNAVAILABLE,
                                true,
                                Duration.ofSeconds(20),
                                null));
        assertThat(ragIndexWorker.processOne()).isTrue();
        advance(19);
        assertThat(ragIndexWorker.processOne()).isFalse();
        advance(1);
        assertThat(ragIndexWorker.processOne()).isTrue();
        advance(59);
        assertThat(ragIndexWorker.processOne()).isFalse();
        advance(1);
        assertThat(ragIndexWorker.processOne()).isTrue();
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].failureCode").value("UPSTREAM_UNAVAILABLE"));
        advance(600);
        assertThat(ragIndexWorker.processOne()).isFalse();
    }

    @Test
    @DisplayName("일시적인 DB 저장 실패는 최대 세 번 시도한 뒤 저장 오류로 종료한다")
    void transientStorageRetriesAreBounded() throws Exception {
        // given
        var source = text(TEXT);
        doThrow(new CannotAcquireLockException("테스트용 잠금 충돌"))
                .when(ragChunkRepository).saveVersionChunks(eq(source.id()), anyLong(), anyList(), anyList(), anyList());

        // when
        ragIndexWorker.processOne();
        advance(9);
        assertThat(ragIndexWorker.processOne()).isFalse();
        advance(1);
        ragIndexWorker.processOne();
        advance(59);
        assertThat(ragIndexWorker.processOne()).isFalse();
        advance(1);
        ragIndexWorker.processOne();

        // then
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].failureCode").value("INDEX_STORAGE_ERROR"));
        advance(600);
        assertThat(ragIndexWorker.processOne()).isFalse();
    }

    @Test
    @DisplayName("DB 제약조건 위반은 자동 재시도하지 않고 저장 오류로 종료한다")
    void permanentStorageFailureIsNotRetried() throws Exception {
        // given
        var source = text(TEXT);
        doThrow(new DataIntegrityViolationException("테스트용 제약조건 위반"))
                .when(ragChunkRepository).saveVersionChunks(eq(source.id()), anyLong(), anyList(), anyList(), anyList());

        // when
        ragIndexWorker.processOne();

        // then
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].failureCode").value("INDEX_STORAGE_ERROR"));
        advance(600);
        assertThat(ragIndexWorker.processOne()).isFalse();
    }

    @Test
    @DisplayName("청크 저장 후 원문 저장이 실패하면 전부 롤백하고 재시도로 검색 준비를 완료한다")
    void partialPublicationRollsBackAndRetries() throws Exception {
        // given
        var source = uploadDocx(TEXT.repeat(50));
        doThrow(new CannotAcquireLockException("테스트용 원문 저장 충돌"))
                .doCallRealMethod().when(ragChunkRepository).saveDocxText(eq(source.id()), anyLong(), anyString());

        // when
        ragIndexWorker.processOne();

        // then
        assertThat(indexedChunkCount(source.id())).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM rag_docx_texts WHERE deliverable_id=?",
                Long.class, source.id())).isZero();
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].status").value("PREPARING"));
        advance(10);
        ragIndexWorker.processOne();
        assertThat(indexedChunkCount(source.id())).isGreaterThan(1);
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].status").value("READY"));
        assertThat(ragChunkRepository.findDocxText(source.id(), 0)).contains(TEXT.repeat(50));
    }

    @Test
    @DisplayName("문서 읽기가 기한을 넘으면 실행을 중단하고 다음 자료를 준비할 수 있다")
    void timedOutReadReleasesWorker() throws Exception {
        // given
        var source = text(TEXT);
        var reading = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        // 실제 120초를 기다리지 않고 문서 읽기가 시작된 뒤 만료 타이머를 실행한다.
        doAnswer(call -> ragIndexTimeoutScheduler.getScheduledThreadPoolExecutor().schedule(() -> {
            try {
                if (!reading.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("문서 읽기가 시작되지 않았습니다.");
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(cancelled);
            }
            advance(120);
            call.<Runnable>getArgument(0).run();
        }, 0, TimeUnit.MILLISECONDS)).when(ragIndexTimeoutScheduler).schedule(any(Runnable.class), any(Instant.class));
        doAnswer(call -> {
            reading.countDown();
            try {
                if (!new CountDownLatch(1).await(10, TimeUnit.SECONDS))
                    throw new AssertionError("시간 초과된 읽기가 중단되지 않았습니다.");
            } catch (InterruptedException cancelled) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
            return call.callRealMethod();
        }).when(ragDocumentReader).read(argThat(deliverable -> deliverable.getId().equals(source.id())));

        // when
        try (var executor = Executors.newSingleThreadExecutor()) {
            var processing = executor.submit(ragIndexWorker::processOne);
            assertThat(reading.await(5, TimeUnit.SECONDS)).isTrue();

            // then
            assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(processing.get(5, TimeUnit.SECONDS)).isTrue();
        }
        assertTimedOutWithoutChunks(source.id());
        doCallRealMethod().when(ragIndexTimeoutScheduler).schedule(any(Runnable.class), any(Instant.class));
        var nextSource = text("다음 자료의 본문입니다.");
        ready();
        assertThat(indexedChunkCount(nextSource.id())).isPositive();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM rag_document_indexes WHERE deliverable_id=?",
                String.class, nextSource.id())).isEqualTo("READY");
    }

    @Test
    @DisplayName("결과 저장 중 시간 초과가 발생하면 부분 청크를 롤백하고 실행을 종료한다")
    void timedOutPublicationRollsBack() throws Exception {
        // given
        var source = uploadDocx(TEXT.repeat(50));
        var saving = new CountDownLatch(1);
        doAnswer(call -> {
            saving.countDown();
            try {
                if (!new CountDownLatch(1).await(10, TimeUnit.SECONDS))
                    throw new AssertionError("시간 초과된 저장이 중단되지 않았습니다.");
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
            return call.callRealMethod();
        }).when(ragChunkRepository).saveDocxText(eq(source.id()), anyLong(), anyString());

        // when
        try (var executor = Executors.newSingleThreadExecutor()) {
            var processing = executor.submit(ragIndexWorker::processOne);
            assertThat(saving.await(5, TimeUnit.SECONDS)).isTrue();
            advance(120);
            ragIndexWorker.dispatch();

            // then
            assertThat(processing.get(5, TimeUnit.SECONDS)).isTrue();
        }
        assertTimedOutWithoutChunks(source.id());
        assertThat(ragChunkRepository.findDocxText(source.id(), 0)).isEmpty();
    }

    @Test
    @DisplayName("원문 행 잠금이 유지되어도 제한 시간 안에 저장을 중단하고 잠금 해제 후 재시도한다")
    void publicationLockWaitIsBounded() throws Exception {
        // given
        var source = text(TEXT);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var locking = executor.submit(() -> new TransactionTemplate(platformTransactionManager)
                    .executeWithoutResult(status -> {
                        jdbcTemplate.queryForObject("SELECT id FROM deliverables WHERE id=? FOR UPDATE", Long.class, source.id());
                        locked.countDown();
                        try {
                            if (!release.await(15, TimeUnit.SECONDS))
                                throw new AssertionError("테스트 잠금 해제가 지연되었습니다.");
                        } catch (InterruptedException cancelled) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(cancelled);
                        }
                    }));
            try {
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();

                // when
                assertThat(executor.submit(ragIndexWorker::processOne).get(10, TimeUnit.SECONDS)).isTrue();

                // then
                assertThat(indexedChunkCount(source.id())).isZero();
                mockMvc.perform(get(statusPath()).with(as(leader)))
                        .andExpect(jsonPath("$.items[0].status").value("PREPARING"));
            } finally {
                release.countDown();
                locking.get(5, TimeUnit.SECONDS);
            }
        }
        advance(10);
        ready();
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].status").value("READY"));
    }

    private DeliverableResponse uploadDocx(String content) throws Exception {
        try (var document = new XWPFDocument(); var bytes = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText(content);
            document.write(bytes);
            return deliverableCommandService.createFileDeliverable(leader, teamId,
                    new UploadDeliverableRequest(null, "Word 자료", null),
                    new MockMultipartFile("file", "notes.docx", "application/octet-stream", bytes.toByteArray()));
        }
    }

    private long indexedChunkCount(long deliverableId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM rag_chunks WHERE deliverable_id=?", Long.class, deliverableId);
    }

    private void assertTimedOutWithoutChunks(long deliverableId) {
        assertThat(indexedChunkCount(deliverableId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT failure_code FROM rag_document_indexes WHERE deliverable_id=?",
                String.class, deliverableId)).isEqualTo("INDEX_TIMEOUT");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM rag_document_indexes WHERE deliverable_id=?",
                String.class, deliverableId)).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("실행 기한 초과와 중단 복구 이후의 응답은 준비 완료로 저장하지 않는다")
    void expiredAndInterruptedIndexesStayFailed() throws Exception {
        text(TEXT);
        when(openAiRagClient.embed(anyList(), any()))
                .thenAnswer(
                        call -> {
                            advance(120);
                            return vectors(call.getArgument(0));
                        });
        ragIndexWorker.processOne();
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].failureCode").value("INDEX_TIMEOUT"));
        text(TEXT);
        when(openAiRagClient.embed(anyList(), any()))
                .thenAnswer(
                        call -> {
                            ragIndexService.recoverInterrupted();
                            return vectors(call.getArgument(0));
                        });
        ragIndexWorker.processOne();
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].failureCode").value("INDEX_INTERRUPTED"));
    }

    @Test
    @DisplayName("지원 문서의 한도를 넘으면 부분 인덱싱 없이 실패하지만 원본은 유지한다")
    void documentLimitsDoNotBreakOriginals() throws Exception {
        var source =
                deliverableCommandService.createFileDeliverable(
                        leader,
                        teamId,
                        new UploadDeliverableRequest(null, "긴 문서", null),
                        new MockMultipartFile(
                                "file",
                                "large.txt",
                                "text/plain",
                                "가"
                                        .repeat(100001)
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ready();
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.items[0].failureCode").value("DOCUMENT_LIMIT_EXCEEDED"));
        assertThat(deliverableQueryService.getDeliverables(leader, teamId, null, 0, 20,
                new DeliverableSearchRequest(null, null, null, null, null)))
                .extracting(DeliverableResponse::id)
                .contains(source.id());
    }

    @Test
    @DisplayName("질문 유료 실행은 사용자별 60초 5건이며 정확히 60초에 다시 허용한다")
    void questionRateWindow() throws Exception {
        text(TEXT);
        ready();
        for (int count = 0; count < 5; count++) ask(leader).andExpect(status().isOk());
        ask(leader)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RAG_RATE_LIMITED"));
        advance(60);
        ask(leader).andExpect(status().isOk());
    }

    @Test
    @DisplayName("동일 사용자 중복과 서버 동시 두 건 한도를 구분하며 종료하면 실행권을 반환한다")
    void concurrentQuestions() throws Exception {
        text(TEXT);
        ready();
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        when(openAiRagClient.answer(anyString(), any()))
                .thenAnswer(
                        call -> {
                            entered.countDown();
                            if (!release.await(10, TimeUnit.SECONDS))
                                throw new IllegalStateException("검증 대기 초과");
                            return ANSWER;
                        });
        try (var calls = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = calls.submit(() -> ragQuestionService.answer(leader, teamId, "예산"));
            var second = calls.submit(() -> ragQuestionService.answer(member, teamId, "예산"));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                ask(leader)
                        .andExpect(status().isTooManyRequests())
                        .andExpect(jsonPath("$.code").value("RAG_IN_PROGRESS"));
                ask(colleague)
                        .andExpect(status().isTooManyRequests())
                        .andExpect(jsonPath("$.code").value("RAG_BUSY"));
            } finally {
                release.countDown();
            }
            assertThat(first.get(5, TimeUnit.SECONDS).answerable()).isTrue();
            assertThat(second.get(5, TimeUnit.SECONDS).answerable()).isTrue();
        }
        ask(colleague).andExpect(status().isOk());
    }

    @Test
    @DisplayName("제공자 장애와 시간 초과는 근거 없음으로 바꾸지 않고 실패 실행도 한도에 포함한다")
    void providerFailuresAreNotAnswers() throws Exception {
        text(TEXT);
        ready();
        for (int count = 0; count < 5; count++) {
            doThrow(
                            new RagProviderFailure(
                                    RagProviderFailure.Kind.TIMEOUT, false, Duration.ZERO, null))
                    .when(openAiRagClient)
                    .embed(anyList(), any());
            ask(leader)
                    .andExpect(status().isGatewayTimeout())
                    .andExpect(jsonPath("$.code").value("RAG_TIMEOUT"));
        }
        ask(leader).andExpect(status().isTooManyRequests());
    }

    @Test
    @DisplayName("다른 팀 자료가 먼저 등록되어 검색 상위를 차지해도 선택 팀 안에서 top-k를 계산한다")
    void filtersTeamBeforeTopK() throws Exception {
        UUID otherLeader = user();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, otherLeader, SpaceMemberRole.USER));
        long otherTeam = teamService.createTeam(otherLeader, spaceId, "다른 팀").id();
        for (int index = 0; index < 25; index++)
            deliverableCommandService.createTextDeliverable(
                    otherLeader,
                    otherTeam,
                    new CreateDeliverableRequest(
                            null, "다른 팀 비공개 자료", null, TEXT));
        var own = text(TEXT);
        ready();
        doAnswer(
                        call -> {
                            String body = call.getArgument(0);
                            assertThat(body).doesNotContain("다른 팀 비공개 자료");
                            assertThat(jsonMapper.readTree(body).path("sources").size()).isEqualTo(1);
                            return ANSWER;
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(own.id()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("두 검색 경로 모두 후보 제한 전에 팀·권한·현재 청크와 색인 버전·준비 상태를 적용한다")
    void searchCandidatesRequireAccessibleCurrentReadySources(boolean keywordOnly) {
        // given
        UUID otherLeader = user();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, otherLeader, SpaceMemberRole.USER));
        long otherTeamId = teamService.createTeam(otherLeader, spaceId, "다른 검색 팀").id();
        for (int index = 0; index < 21; index++) {
            deliverableCommandService.createTextDeliverable(otherLeader, otherTeamId,
                    new CreateDeliverableRequest(null, "다른 팀 자료", null, "policy_code 비공개 " + index));
        }
        var staleChunk = text("policy_code 과거 청크");
        var staleIndex = text("policy_code 과거 색인");
        var preparing = text("policy_code 준비 중");
        var missingIndex = text("policy_code 색인 없음");
        var current = text("policy_code 현재 자료");
        if (keywordOnly) {
            doAnswer(call -> {
                List<String> texts = call.getArgument(0);
                return texts.stream().map(text -> vector(-1)).toList();
            }).when(openAiRagClient).embed(anyList(), any());
        }
        ready();
        // 수정 과정의 정리 동작과 독립적으로 검색 SQL의 버전·상태 조건을 검증한다.
        jdbcTemplate.update("UPDATE deliverables SET version=1 WHERE id IN (?, ?)", staleChunk.id(), staleIndex.id());
        jdbcTemplate.update("UPDATE rag_document_indexes SET source_version=1 WHERE deliverable_id=?", staleChunk.id());
        jdbcTemplate.update("UPDATE rag_chunks SET source_version=1 WHERE deliverable_id=?", staleIndex.id());
        jdbcTemplate.update("UPDATE rag_document_indexes SET status='PREPARING' WHERE deliverable_id=?", preparing.id());
        jdbcTemplate.update("DELETE FROM rag_document_indexes WHERE deliverable_id=?", missingIndex.id());
        String question = keywordOnly ? "policy_code" : "안내";

        // when
        var memberGroups = ragSearchRepository.searchCurrentSources(teamId, member, question, vector(1));
        var managerGroups = ragSearchRepository.searchCurrentSources(teamId, manager, question, vector(1));
        var pendingGroups = ragSearchRepository.searchCurrentSources(teamId, pending, question, vector(1));
        var otherTeamGroups = ragSearchRepository.searchCurrentSources(otherTeamId, member, question, vector(1));

        // then
        assertThat(memberGroups).hasSize(1);
        assertThat(memberGroups.getFirst().sources()).singleElement().satisfies(source -> {
            assertThat(source.deliverableId()).isEqualTo(current.id());
            assertThat(source.deliverableVersion()).isZero();
        });
        assertThat(managerGroups).isEqualTo(memberGroups);
        assertThat(pendingGroups).isEmpty();
        assertThat(otherTeamGroups).isEmpty();
    }

    @Test
    @DisplayName("키워드 일치 수와 벡터 거리의 경로별 순위를 번갈아 보존하고 동일 본문 출처 수를 유지한다")
    void searchCandidatesPreserveRouteRanksAndGroupedSourceCounts() {
        // given
        String keywordBest = "policy_code refund_rule 모두 일치";
        for (int index = 0; index < 7; index++) text(keywordBest);
        doAnswer(call -> {
            List<String> texts = call.getArgument(0);
            return texts.stream().map(text -> vector(-1)).toList();
        }).when(openAiRagClient).embed(anyList(), any());
        ready();
        String keywordOther = "policy_code 하나 일치";
        text(keywordOther);
        float[] fartherEmbedding = vector(1);
        fartherEmbedding[1] = 1;
        doReturn(List.of(fartherEmbedding)).when(openAiRagClient).embed(anyList(), any());
        ready();
        String vectorBest = "가장 가까운 의미 근거";
        text(vectorBest);
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        ready();
        String vectorOther = "다음 의미 근거";
        text(vectorOther);
        float[] nearerEmbedding = vector(1);
        nearerEmbedding[1] = 0.5f;
        doReturn(List.of(nearerEmbedding)).when(openAiRagClient).embed(anyList(), any());
        ready();

        // when
        var groups = ragSearchRepository.searchCurrentSources(teamId, member, "policy_code refund_rule", vector(1));

        // then
        assertThat(groups).extracting(RagContentGroup::content)
                .containsExactly(keywordBest, vectorBest, keywordOther, vectorOther);
        assertThat(groups.getFirst().totalSourceCount()).isEqualTo(7);
        assertThat(groups.getFirst().sources()).hasSize(5);
        assertThat(groups.getFirst().sources()).allSatisfy(source -> {
            assertThat(source.content()).isEqualTo(keywordBest);
            assertThat(source.startLine()).isEqualTo(1);
            assertThat(source.endLine()).isEqualTo(1);
            assertThat(source.headingPath()).isEmpty();
            assertThat(source.pageNumber()).isNull();
        });
    }

    @Test
    @DisplayName("벡터 거리 밖의 식별자 근거를 찾고 다른 식별자의 접두어와 혼동하지 않는다")
    void identifierFindsEvidenceOutsideVectorThreshold() throws Exception {
        String definition = "cancellation_reason VARCHAR(300)";
        var source = text(definition);
        text("cancellation_reason_extra VARCHAR(999)");
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        doAnswer(
                        call -> {
                            var sources =
                                    modelSources(call.getArgument(0));
                            assertThat(sources.size()).isEqualTo(1);
                            assertThat(sources.path("S1").path("content").asString())
                                    .isEqualTo(definition);
                            return groundedAnswer(definition, "300자입니다.");
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        for (String question :
                List.of(
                        "CANCELLATION_REASON 길이는?",
                        "`cancellation_reason` 길이는?",
                        "\"cancellation_reason\" 길이는?")) {
            ask(member, question)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.references.length()").value(1))
                    .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                    .andExpect(jsonPath("$.references[0].quote").value(definition));
        }
        ask(member, "cancellation_reason_unknown 길이는?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_RELEVANT_SOURCES"));
    }

    @Test
    @DisplayName("따옴표 유무와 관계없이 한국어 핵심어로 거리 밖 근거를 검색한다")
    void koreanKeywordsDoNotRequireQuotationMarks() throws Exception {
        String policy = "참가 취소 정책은 행사 3일 전까지입니다.";
        var source = text(policy);
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        when(openAiRagClient.answer(anyString(), any())).thenReturn(groundedAnswer(policy, policy));
        for (String question : List.of("참가 취소 정책 기준은?", "\"참가 취소 정책\" 기준은?")) {
            ask(member, question)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                    .andExpect(jsonPath("$.references[0].quote").value(policy));
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "환불은 누가 처리하나요?|환불 처리는 회계 담당자가 맡습니다.",
            "장비 반납 기한이 언제야?|장비는 행사 다음 날까지 반납합니다.",
            "행사 신청 정원은 몇 명인가요?|행사 신청 정원은 40명입니다."
    })
    @DisplayName("조사와 질문 표현을 제외한 한국어 핵심어로 벡터 거리 밖 원문을 찾아 인용한다")
    void koreanQuestionsRetrieveEvidenceOutsideVectorThreshold(String question, String content) throws Exception {
        var source = text(content);
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        when(openAiRagClient.answer(anyString(), any())).thenReturn(groundedAnswer(content, content));
        ask(member, question)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].quote").value(content));
    }

    @Test
    @DisplayName("복합어는 원형이나 구성 단어 전체로 찾고 일부 단어만 맞는 문서는 제외한다")
    void compoundMatchesSpacedWordsWithoutMatchingOnlyOneComponent() throws Exception {
        String content = "학생 회관 대여는 3일 전 신청합니다.";
        var source = text(content);
        text("학생 상담은 금요일입니다.");
        doAnswer(call -> {
            List<String> texts = call.getArgument(0);
            return texts.stream().map(text -> vector(-1)).toList();
        }).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            JsonNode input = jsonMapper.readTree((String) call.getArgument(0));
            assertThat(input.path("groups").size()).isEqualTo(1);
            return groundedAnswer(content, content);
        });
        ask(member, "학생회관?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()));
    }

    @Test
    @DisplayName("같은 본문이 많아도 질문과 제목이 일치한 문서의 대표 출처를 우선 전달한다")
    void matchingTitleKeepsItsDocumentWithinSourceLimit() throws Exception {
        for (int index = 0; index < 7; index++) text(TEXT);
        var source = deliverableCommandService.createTextDeliverable(leader, teamId, new CreateDeliverableRequest(
                null, "학생회관", null, TEXT));
        ready();
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            JsonNode input = jsonMapper.readTree((String) call.getArgument(0));
            assertThat(input.path("groups").size()).isEqualTo(1);
            assertThat(input.path("sources").size()).isEqualTo(5);
            assertThat(input.path("sources").path("S1").path("deliverableId").asLong()).isEqualTo(source.id());
            assertThat(input.path("sources").path("S1").path("title").asString()).isEqualTo("학생회관");
            return ANSWER;
        });
        ask(member, "학생회관?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].quote").value(TEXT));
        doReturn(groundedAnswer("학생회관", "학생회관입니다."))
                .when(openAiRagClient).answer(anyString(), any());
        ask(member, "학생회관?")
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("RAG_INVALID_RESPONSE"));
    }

    @Test
    @DisplayName("복합어 구성 단어 일부를 제외해야 할 때는 나머지 단어만으로 일치시키지 않는다")
    void compoundDoesNotMatchAfterDroppingShortComponent() throws Exception {
        text("전시 안내는 금요일에 배포합니다.");
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        ask(member, "전시관?").andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_RELEVANT_SOURCES"));
    }

    @Test
    @DisplayName("복합어 원형과 구성 단어가 함께 있어도 하나의 핵심어로만 순위를 계산한다")
    void compoundCountsOnceInKeywordRanking() throws Exception {
        text("학생회관 학생 회관 운영 안내입니다.");
        String content = "환불 신청은 금요일까지입니다.";
        var source = text(content);
        doAnswer(call -> {
            List<String> texts = call.getArgument(0);
            return texts.stream().map(text -> vector(-1)).toList();
        }).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        when(openAiRagClient.answer(anyString(), any())).thenReturn(groundedAnswer(content, content));
        ask(member, "학생회관 환불 신청은?").andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"TEXT", "MD"})
    @DisplayName("TEXT와 MD의 뒤쪽 청크도 절 제목으로 검색하고 제목 경로와 원래 인용 위치를 제공한다")
    void koreanHeadingPathFindsBodyWithoutChangingCitation(String format) throws Exception {
        String body = "# 학생회관\n\n" + "가".repeat(1000) + "\n\n" + TEXT;
        var source = format.equals("TEXT") ? text(body) : deliverableCommandService.createFileDeliverable(leader, teamId,
                new UploadDeliverableRequest(null, "운영 안내", null),
                new MockMultipartFile("file", "guide.md", "text/markdown",
                        body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        doAnswer(call -> {
            List<String> texts = call.getArgument(0);
            return texts.stream().map(text -> vector(-1)).toList();
        }).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        answerUsingQuote(TEXT, ANSWER);
        ask(member, "학생회관?").andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].headingPath[0]").value("학생회관"))
                .andExpect(jsonPath("$.references[0].startLine").value(3))
                .andExpect(jsonPath("$.references[0].endLine").value(5))
                .andExpect(jsonPath("$.references[0].quote").value(TEXT));
    }

    @Test
    @DisplayName("문서 토큰에는 질문의 다섯 개 제한을 적용하지 않아 뒤쪽 근거도 검색한다")
    void laterDocumentTermsRemainSearchable() throws Exception {
        String content = "행사 장소와 예산, 장비, 홍보, 설문, 발표, 준비물은 회의에서 논의했습니다.\n"
                + "보증금 환급은 시설 담당자에게 문의합니다.";
        var source = text(content);
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        when(openAiRagClient.answer(anyString(), any())).thenReturn(groundedAnswer(content, content));
        ask(member, "보증금 환급은?").andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()));
    }

    @Test
    @DisplayName("같은 본문의 다른 제목과 복사본 수를 합산하지 않고 한 출처의 최선 일치 수로 순위를 정한다")
    void keywordGroupScoreUsesBestIndividualSource() throws Exception {
        String shared = "접수는 담당자에게 문의합니다.";
        for (String title : List.of("환불", "일정", "환불", "환불", "환불", "환불"))
            deliverableCommandService.createTextDeliverable(leader, teamId, new CreateDeliverableRequest(
                    null, title, null, shared));
        String content = "환불 일정은 월요일입니다.";
        var source = text(content);
        doAnswer(call -> {
            List<String> texts = call.getArgument(0);
            return texts.stream().map(text -> vector(-1)).toList();
        }).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            JsonNode input = jsonMapper.readTree((String) call.getArgument(0));
            assertThat(input.path("groups").path("G1").path("content").asString()).isEqualTo(content);
            return groundedAnswer(content, content);
        });
        ask(member, "환불 일정은?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()));
    }

    @Test
    @DisplayName("기존 자료의 한국어 토큰 재구축은 원문·위치·벡터·준비 상태를 유지하며 외부 호출 없이 완료한다")
    void keywordRebuildPreservesExistingEvidenceAndEmbedding() throws Exception {
        var source = text(TEXT);
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        jdbcTemplate.update(
                "UPDATE rag_chunks SET keyword_rule_version=0,korean_body_tokens='{}',"
                        + "korean_context_tokens='{}' WHERE deliverable_id=?",
                source.id());
        String query =
                "SELECT"
                    + " id,source_version,content,heading_path::text,start_line,end_line,embedding::text"
                    + " FROM rag_chunks WHERE deliverable_id=? ORDER BY ordinal";
        var original = jdbcTemplate.queryForList(query, source.id());
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        ask(member)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_RELEVANT_SOURCES"));
        doThrow(new AssertionError("토큰 재구축에 외부 호출은 필요하지 않음")).when(openAiRagClient).embed(anyList(), any());
        ragKeywordIndexService.rebuildBatch();
        assertThat(jdbcTemplate.queryForList(query, source.id())).isEqualTo(original);
        mockMvc.perform(get(statusPath()).with(as(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readyCount").value(1));
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        ask(member)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()));
    }

    @Test
    @DisplayName("한국어 핵심어가 없어도 영문 식별자 검색과 벡터 검색을 유지한다")
    void missingKoreanTermsKeepOtherSearchRoutes() throws Exception {
        String content = "refund_policy: 행사 3일 전까지 취소할 수 있습니다.";
        var source = text(content);
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        when(openAiRagClient.answer(anyString(), any())).thenReturn(groundedAnswer(content, content));
        ask(member, "refund_policy?").andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()));
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ask(member, "무엇인가요?").andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()));
    }

    @Test
    @DisplayName("토큰 재구축 중 원문이 수정되면 이전 결과를 새 버전에 반영하지 않는다")
    void changedDocumentRejectsOldKeywordRebuild() throws Exception {
        var source = text(TEXT);
        ready();
        jdbcTemplate.update("UPDATE rag_chunks SET keyword_rule_version=0 WHERE deliverable_id=?", source.id());
        String changed = "장비 반납은 월요일입니다.";
        doAnswer(call -> {
            var request = jsonMapper.readValue(jsonMapper.writeValueAsString(
                    Map.of("expectedVersion", 0, "text", changed)), UpdateDeliverableRequest.class);
            deliverableCommandService.update(leader, source.id(), request, null);
            return call.callRealMethod();
        }).when(ragKoreanKeywords).documentTokens(TEXT);
        ragKeywordIndexService.rebuildBatch();
        ask(member).andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_READY_SOURCES"));
        ready();
        doReturn(groundedAnswer(changed, changed)).when(openAiRagClient).answer(anyString(), any());
        ask(member, "장비 반납은?").andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableVersion").value(1))
                .andExpect(jsonPath("$.references[0].quote").value(changed));
    }

    @Test
    @DisplayName("키워드 근거를 먼저 전달하고 빈자리만 중복 없는 벡터 근거로 보완한다")
    void preservesKeywordEvidenceAndFillsVacancies() throws Exception {
        String policy = "refund_policy 기간은 행사 3일 전까지입니다.";
        var shared = text(policy);
        float[] fartherEmbedding = vector(1);
        fartherEmbedding[1] = 1;
        doReturn(List.of(fartherEmbedding)).when(openAiRagClient).embed(anyList(), any());
        ready();
        text("다른 행사 안내입니다.");
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(
                        call -> {
                            var sources =
                                    modelSources(call.getArgument(0));
                            assertThat(sources.size()).isEqualTo(2);
                            assertThat(sources.path("S1").path("deliverableId").asLong())
                                    .isEqualTo(shared.id());
                            return groundedAnswer(policy, "행사 3일 전까지입니다.");
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        ask(member, "refund_policy 기간은?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(shared.id()));
    }

    @Test
    @DisplayName("두 경로의 후보에서 재순위화가 선택한 의미 근거로 답변한다")
    void answerUsesRerankedEvidence() throws Exception {
        for (int index = 0; index < 6; index++) text("policy_code 정책 항목 " + index);
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        String evidence = "별도의 의미 근거입니다.";
        text(evidence);
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        ready();
        when(openAiRagClient.rerank(anyString(), anyString(), anyString(), any())).thenAnswer(call -> {
            var body = jsonMapper.readTree((String) call.getArgument(2));
            var candidates = new ArrayList<>(body.path("groups").properties());
            assertThat(candidates).hasSize(7);
            candidates.sort(Comparator.comparing(entry -> !entry.getValue().path("content").asString().equals(evidence)));
            return jsonMapper.writeValueAsString(Map.of("groupIds",
                    candidates.stream().limit(5).map(Map.Entry::getKey).toList()));
        });
        when(openAiRagClient.answer(anyString(), any())).thenReturn(groundedAnswer(evidence, evidence));
        ask(member, "policy_code?").andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value(evidence));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"groupIds\":[]}", "{\"groupIds\":[\"missing\"]}",
            "{\"groupIds\":[\"G1\",\"G1\"]}", "{\"groupIds\":[1]}",
            "{\"groupIds\":[\"G1\"],\"extra\":true}"})
    @DisplayName("잘못된 재순위화 응답은 근거 없음이나 다른 검색 결과로 대체하지 않는다")
    void invalidRerankFailsQuestion(String response) throws Exception {
        text(TEXT);
        ready();
        when(openAiRagClient.rerank(anyString(), anyString(), anyString(), any())).thenReturn(response);
        ask(member).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("RAG_INVALID_RESPONSE"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("재순위화나 답변 생성 중 선택하지 않은 후보가 삭제되어도 응답하지 않는다")
    void removedRerankCandidateStopsAnswer(boolean removeDuringRerank) throws Exception {
        for (int index = 0; index < 6; index++) text("예산 자료 " + index);
        String removedContent = "삭제될 별도 예산 자료입니다.";
        var removed = text(removedContent);
        ready();
        when(openAiRagClient.rerank(anyString(), anyString(), anyString(), any())).thenAnswer(call -> {
            var groups = jsonMapper.readTree((String) call.getArgument(2)).path("groups");
            assertThat(groups.size()).isEqualTo(7);
            if (removeDuringRerank) jdbcTemplate.update("DELETE FROM deliverables WHERE id=?", removed.id());
            return jsonMapper.writeValueAsString(Map.of("groupIds",
                    groups.properties().stream()
                            .filter(entry -> !entry.getValue().path("content").asString().equals(removedContent))
                            .limit(5).map(Map.Entry::getKey).toList()));
        });
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            jdbcTemplate.update("DELETE FROM deliverables WHERE id=?", removed.id());
            return UNKNOWN;
        });
        ask(member).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
    }

    @Test
    @DisplayName("키워드 후보도 팀 조건을 먼저 적용하고 다른 팀의 같은 키워드를 전달하지 않는다")
    void keywordSearchKeepsTeamScopeBeforeCandidateLimit() throws Exception {
        UUID otherLeader = user();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, otherLeader, SpaceMemberRole.USER));
        long otherTeam = teamService.createTeam(otherLeader, spaceId, "다른 자료 팀").id();
        for (int index = 0; index < 20; index++)
            deliverableCommandService.createTextDeliverable(
                    otherLeader,
                    otherTeam,
                    new CreateDeliverableRequest(
                            null,
                            "비공개",
                            null,
                            "room_code 비공개 " + index));
        String content = "room_code 는 A101입니다.";
        var own = text(content);
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        doAnswer(
                        call -> {
                            String body = call.getArgument(0);
                            assertThat(body).doesNotContain("비공개");
                            return groundedAnswer(content, "A101입니다.");
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        ask(member, "room_code 는?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(own.id()));
    }

    @Test
    @DisplayName("키워드로 찾은 원문도 생성 중 변경되면 답변 전체를 폐기한다")
    void changedKeywordSourceInvalidatesAnswer() throws Exception {
        String content = "refund_policy 기간은 행사 3일 전까지입니다.";
        var source = text(content);
        doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        doAnswer(
                        call -> {
                            var update =
                                    jsonMapper.convertValue(
                                            Map.of("expectedVersion", 0, "text", "기간 변경"),
                                            UpdateDeliverableRequest.class);
                            deliverableCommandService.update(leader, source.id(), update, null);
                            return groundedAnswer(content, "행사 3일 전까지입니다.");
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        ask(member, "refund_policy 기간은?")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
    }

    @Test
    @DisplayName("동일 본문은 한 번만 전달하고 뒤의 서로 다른 근거로 최대 다섯 개를 채운다")
    void duplicateContentDoesNotDisplaceDistinctEvidence() throws Exception {
        var representative = text(TEXT);
        for (int index = 0; index < 4; index++) text(TEXT);
        List<String> distinctContents =
                List.of("홍보비는 5만 원입니다.", "장소는 학생회관입니다.", "행사는 금요일입니다.", "신청은 무료입니다.");
        distinctContents.forEach(this::text);
        ready();
        doAnswer(
                        call -> {
                            var sources =
                                    modelSources(call.getArgument(0));
                            assertThat(sources.size()).isEqualTo(9);
                            var contents = new ArrayList<String>();
                            for (var entry : sources.properties())
                                contents.add(entry.getValue().path("content").asString());
                            assertThat(new LinkedHashSet<>(contents))
                                    .containsExactly(
                                            TEXT,
                                            distinctContents.get(0),
                                            distinctContents.get(1),
                                            distinctContents.get(2),
                                            distinctContents.get(3));
                            return ANSWER;
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        ask(member)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(representative.id()))
                .andExpect(jsonPath("$.references[0].deliverableVersion").value(0))
                .andExpect(jsonPath("$.references[0].quote").value(TEXT));
        mockMvc.perform(get(statusPath()).with(as(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readyCount").value(9))
                .andExpect(jsonPath("$.totalElements").value(9));
    }

    @Test
    @DisplayName("수치·부정·공백이 다른 본문은 합치지 않고 서로 다른 근거로 전달한다")
    void differentFactsAndWhitespaceRemainDistinct() throws Exception {
        List<String> contents =
                List.of(
                        "행사 3일 전까지 전액 환불합니다.",
                        "행사 2일 전까지 전액 환불합니다.",
                        "행사 3일 전까지 전액 환불하지 않습니다.",
                        "행사  3일 전까지 전액 환불합니다.");
        contents.forEach(this::text);
        text(contents.getFirst());
        ready();
        doAnswer(
                        call -> {
                            var sources =
                                    modelSources(call.getArgument(0));
                            var deliveredContents = new ArrayList<String>();
                            for (var entry : sources.properties())
                                deliveredContents.add(entry.getValue().path("content").asString());
                            assertThat(new LinkedHashSet<>(deliveredContents)).containsExactlyElementsOf(contents);
                            return UNKNOWN;
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        ask(member).andExpect(status().isOk());
    }

    @Test
    @DisplayName("동일 본문은 한 번 전달하고 가까운 출처와 다른 문서의 출처를 모두 보존한다")
    void duplicateBodyRetainsIndividualSources() throws Exception {
        text(TEXT);
        float[] fartherEmbedding = vector(1);
        fartherEmbedding[1] = 1;
        doReturn(List.of(fartherEmbedding)).when(openAiRagClient).embed(anyList(), any());
        ready();
        var closer = text(TEXT);
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(
                        call -> {
                            var sources =
                                    modelSources(call.getArgument(0));
                            assertThat(sources.size()).isEqualTo(2);
                            assertThat(sources.path("S1").path("deliverableId").asLong())
                                    .isEqualTo(closer.id());
                            return ANSWER;
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(closer.id()))
                .andExpect(jsonPath("$.references[0].deliverableVersion").value(0))
                .andExpect(jsonPath("$.references[0].startLine").value(1))
                .andExpect(jsonPath("$.references[0].endLine").value(1));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 4})
    @DisplayName("인용한 본문의 출처가 생략되면 모델 한계를 보존하며 일부 출처 안내를 제공한다")
    void citedSourceListLimitation(int modelLimitationCount) throws Exception {
        for (int index = 0; index < 6; index++) text(TEXT);
        ready();
        var modelLimitations = new ArrayList<String>();
        for (int index = 0; index < modelLimitationCount; index++)
            modelLimitations.add("자료에서 확인할 수 없는 항목 " + index);
        ObjectNode answer = (ObjectNode) jsonMapper.readTree(ANSWER);
        answer.set("unanswered", jsonMapper.valueToTree(modelLimitations));
        when(openAiRagClient.answer(anyString(), any())).thenReturn(jsonMapper.writeValueAsString(answer));

        var response = ask(member).andExpect(status().isOk()).andReturn().getResponse();
        JsonNode body = jsonMapper.readTree(response.getContentAsString());
        assertThat(body.path("limitations").get(0).asString())
                .isEqualTo("답변에 사용한 본문의 출처가 일부 생략되어, 표시된 출처를 전체 자료 목록으로 볼 수 없습니다.");
        assertThat(jsonMapper.treeToValue(body.path("limitations"), String[].class))
                .hasSize(modelLimitationCount + 1)
                .containsAll(modelLimitations);
    }

    @Test
    @DisplayName("인용하지 않은 본문의 출처 생략은 답변의 추가 확인 사항으로 제공하지 않는다")
    void uncitedSourceListDoesNotAddLimitation() throws Exception {
        text(TEXT);
        for (int index = 0; index < 6; index++) text("회의 장소는 학생회관입니다.");
        ready();
        answerUsingQuote(TEXT, ANSWER);

        ask(member).andExpect(status().isOk()).andExpect(jsonPath("$.limitations").isEmpty());
    }

    @Test
    @DisplayName("출처를 일부만 제공해도 근거 없는 답변의 인용과 한계 배열은 비어 있다")
    void unavailableAnswerHasNoSourceListLimitation() throws Exception {
        for (int index = 0; index < 6; index++) text(TEXT);
        ready();
        when(openAiRagClient.answer(anyString(), any())).thenReturn(UNKNOWN);

        ask(member)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answerable").value(false))
                .andExpect(jsonPath("$.references").isEmpty())
                .andExpect(jsonPath("$.limitations").isEmpty());
    }

    @Test
    @DisplayName("모델의 추가 확인 사항이 네 개를 초과하면 조용히 버리지 않고 실패한다")
    void tooManyModelLimitationsFail() throws Exception {
        text(TEXT);
        ready();
        ObjectNode answer = (ObjectNode) jsonMapper.readTree(ANSWER);
        answer.set(
                "unanswered", jsonMapper.valueToTree(List.of("한계1", "한계2", "한계3", "한계4", "한계5")));
        when(openAiRagClient.answer(anyString(), any())).thenReturn(jsonMapper.writeValueAsString(answer));

        ask(member)
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("RAG_INVALID_RESPONSE"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("벡터와 키워드 각각에서 복사본 스물다섯 개가 다른 본문의 후보 자리를 차지하지 않는다")
    void repeatedBodyDoesNotFillCandidatePool(boolean keywordOnly) throws Exception {
        String repeated = "refund_policy 예산은 30만 원입니다.";
        for (int index = 0; index < 25; index++) text(repeated);
        List<String> distinct = List.of("refund_policy 홍보비는 5만 원입니다.",
                "refund_policy 장소는 학생회관입니다.", "refund_policy 행사는 금요일입니다.",
                "refund_policy 신청은 무료입니다.");
        distinct.forEach(this::text);
        if (keywordOnly) doReturn(List.of(vector(-1))).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            JsonNode input = jsonMapper.readTree((String) call.getArgument(0));
            var bodies = new ArrayList<String>();
            for (JsonNode group : input.path("groups")) bodies.add(group.path("content").asString());
            assertThat(bodies).hasSize(5).contains(repeated).containsAll(distinct);
            for (JsonNode group : input.path("groups")) {
                if (group.path("content").asString().equals(repeated))
                    assertThat(group.path("sourcesTruncated").asBoolean()).isTrue();
            }
            return UNKNOWN;
        });
        ask(member, keywordOnly ? "refund_policy 규정은?" : "행사 안내는?")
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("동일한 일치도의 복사본을 추가해도 복사본 수만으로 본문 그룹의 순위가 오르지 않는다")
    void copiesDoNotBoostGroupRank() throws Exception {
        String keywordWinner = "refund_policy alpha_code 기간은 3일입니다.";
        float[] farther = vector(1);
        farther[1] = 1;
        doReturn(List.of(farther)).when(openAiRagClient).embed(anyList(), any());
        text(keywordWinner);
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        String vectorWinner = "refund_policy 규정입니다.";
        text(vectorWinner);
        ready();
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            JsonNode groups = jsonMapper.readTree((String) call.getArgument(0)).path("groups");
            assertThat(groups.path("G1").path("content").asString()).isEqualTo(vectorWinner);
            assertThat(groups.path("G2").path("content").asString()).isEqualTo(keywordWinner);
            return UNKNOWN;
        });
        ask(member, "refund_policy alpha_code 규정은?").andExpect(status().isOk());
        doReturn(List.of(farther)).when(openAiRagClient).embed(anyList(), any());
        for (int index = 0; index < 25; index++) text(keywordWinner);
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        ask(member, "refund_policy alpha_code 규정은?").andExpect(status().isOk());
    }

    @Test
    @DisplayName("같은 본문을 다른 문서에서 인용할 수 있고 문서별 제목·제목 경로·줄 위치를 유지한다")
    void sharedBodyCanCiteEitherDocument() throws Exception {
        var first = uploadBudget("프로젝트 A");
        var second = uploadBudget("프로젝트 B");
        ready();
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            JsonNode input = jsonMapper.readTree((String) call.getArgument(0));
            var matchingGroups = new ArrayList<String>();
            for (var entry : input.path("groups").properties()) {
                if (entry.getValue().path("content").asString().contains(TEXT))
                    matchingGroups.add(entry.getKey());
            }
            assertThat(matchingGroups).hasSize(1);
            var matchingDocuments = new ArrayList<Long>();
            String sourceId = null;
            for (var entry : input.path("sources").properties()) {
                JsonNode source = entry.getValue();
                assertThat(source.has("content")).isFalse();
                if (!source.path("groupId").asString().equals(matchingGroups.getFirst())) continue;
                matchingDocuments.add(source.path("deliverableId").asLong());
                if (source.path("deliverableId").asLong() == second.id()) sourceId = entry.getKey();
            }
            assertThat(matchingDocuments).containsExactlyInAnyOrder(first.id(), second.id());
            assertThat(sourceId).isNotNull();
            return ANSWER.replace("S1", sourceId);
        });
        ask(member)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(second.id()))
                .andExpect(jsonPath("$.references[0].title").value("프로젝트 B"))
                .andExpect(jsonPath("$.references[0].headingPath[0]").value("프로젝트 B"))
                .andExpect(jsonPath("$.references[0].headingPath[1]").value("예산"))
                .andExpect(jsonPath("$.references[0].startLine").value(7))
                .andExpect(jsonPath("$.references[0].endLine").value(9));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("한 문서의 반복 구간이 다른 문서의 대표 출처를 밀어내지 않고 그 문서를 인용할 수 있다")
    void repeatedLocationsPreserveOtherDocument(boolean keywordOnly) throws Exception {
        String section = "## 예산\n\nrefund_policy " + TEXT;
        var repeated = deliverableCommandService.createTextDeliverable(leader, teamId, new CreateDeliverableRequest(
                null, "프로젝트 A", null,
                String.join("\n\n", Collections.nCopies(6, section))));
        var other = deliverableCommandService.createTextDeliverable(leader, teamId, new CreateDeliverableRequest(
                null, "프로젝트 B", null, section));
        if (keywordOnly)
            doAnswer(call -> {
                List<String> texts = call.getArgument(0);
                return texts.stream().map(text -> vector(-1)).toList();
            }).when(openAiRagClient).embed(anyList(), any());
        ready();
        doAnswer(call -> vectors(call.getArgument(0))).when(openAiRagClient).embed(anyList(), any());
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            JsonNode input = jsonMapper.readTree((String) call.getArgument(0));
            assertThat(input.path("groups").size()).isEqualTo(1);
            assertThat(input.path("groups").path("G1").path("content").asString()).isEqualTo(section);
            assertThat(input.path("groups").path("G1").path("sourcesTruncated").asBoolean()).isTrue();
            assertThat(input.path("sources").size()).isEqualTo(5);
            var documentIds = new ArrayList<Long>();
            var repeatedStartLines = new ArrayList<Integer>();
            String otherSourceId = null;
            for (var entry : input.path("sources").properties()) {
                JsonNode source = entry.getValue();
                documentIds.add(source.path("deliverableId").asLong());
                if (source.path("deliverableId").asLong() == other.id())
                    otherSourceId = entry.getKey();
                else repeatedStartLines.add(source.path("startLine").asInt());
            }
            assertThat(documentIds.subList(0, 2)).containsExactly(repeated.id(), other.id());
            assertThat(repeatedStartLines).containsExactly(1, 5, 9, 13);
            assertThat(otherSourceId).isNotNull();
            return ANSWER.replace("S1", otherSourceId);
        });
        ask(member, keywordOnly ? "refund_policy 규정은?" : "프로젝트 B의 예산은?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(other.id()))
                .andExpect(jsonPath("$.references[0].title").value("프로젝트 B"))
                .andExpect(jsonPath("$.references[0].startLine").value(1))
                .andExpect(jsonPath("$.references[0].endLine").value(3))
                .andExpect(jsonPath("$.references[0].quote").value(TEXT));
    }

    @Test
    @DisplayName("전체 출처 한도에서도 문서별 대표 위치를 먼저 확보하고 반복 위치는 남는 자리에 배분한다")
    void documentRepresentativesPrecedeRepeatedLocationsAcrossGroups() throws Exception {
        for (int group = 0; group < 5; group++) {
            String section = "## 정책 " + group + "\n\n" + TEXT;
            int documentCount = group == 0 ? 1 : 5;
            for (int document = 0; document < documentCount; document++) {
                deliverableCommandService.createTextDeliverable(leader, teamId, new CreateDeliverableRequest(
                        null, "그룹 " + group + " 문서 " + document, null,
                        document == 0 ? String.join("\n\n", Collections.nCopies(6, section)) : section));
            }
        }
        ready();
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            JsonNode input = jsonMapper.readTree((String) call.getArgument(0));
            assertThat(input.path("groups").size()).isEqualTo(5);
            assertThat(input.path("sources").size()).isEqualTo(20);
            var documentIds = new HashSet<Long>();
            for (JsonNode source : input.path("sources")) {
                assertThat(documentIds.add(source.path("deliverableId").asLong())).isTrue();
                assertThat(source.path("startLine").asInt()).isEqualTo(1);
            }
            return UNKNOWN;
        });
        ask(member).andExpect(status().isOk());
    }

    @Test
    @DisplayName("인용하지 않은 동일 본문 출처가 생성 중 삭제되어도 답변을 반환하지 않는다")
    void deletedDuplicateInvalidatesAnswer() throws Exception {
        text(TEXT);
        var duplicate = text(TEXT);
        ready();
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            deliverableCommandService.delete(leader, duplicate.id(), 0L);
            return ANSWER;
        });
        ask(member).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
    }

    @Test
    @DisplayName("장문과 다수의 출처에도 본문·입력·출처 상한을 지키고 생략한 출처가 있음을 표시한다")
    void repeatedLongSourcesRespectContextLimits() throws Exception {
        for (int group = 0; group < 5; group++) {
            String content = "본문" + group + "가".repeat(697);
            for (int copy = 0; copy < 8; copy++) {
                deliverableCommandService.createTextDeliverable(leader, teamId, new CreateDeliverableRequest(null,
                        "제".repeat(100), null, content));
            }
        }
        ready();
        when(openAiRagClient.answer(anyString(), any())).thenAnswer(call -> {
            String body = call.getArgument(0);
            JsonNode input = jsonMapper.readTree(body);
            assertThat(input.path("groups").size()).isEqualTo(5);
            assertThat(input.path("sources").size()).isLessThanOrEqualTo(20);
            int characters = 0;
            var counts = new HashMap<String, Integer>();
            for (var entry : input.path("sources").properties())
                counts.merge(entry.getValue().path("groupId").asString(), 1, Integer::sum);
            for (var entry : input.path("groups").properties()) {
                characters += entry.getValue().path("content").asString().length();
                assertThat(entry.getValue().path("sourcesTruncated").asBoolean()).isTrue();
                assertThat(counts.get(entry.getKey())).isBetween(1, 5);
            }
            assertThat(characters).isBetween(1, 5000);
            assertThat(jsonMapper.writeValueAsBytes(List.of(
                    Map.of("role", "system", "content", ragPrompt.instructions()),
                    Map.of("role", "user", "content", body))).length).isLessThanOrEqualTo(32768);
            return UNKNOWN;
        });
        ask(member).andExpect(status().isOk());
    }

    private DeliverableResponse uploadBudget(String title) {
        return deliverableCommandService.createFileDeliverable(leader, teamId,
                new UploadDeliverableRequest(null, title, null),
                new MockMultipartFile("file", "budget.md", "text/markdown",
                        ("# " + title + "\n\n## 서문\n\n서문 " + title + "\n\n## 예산\n\n" + TEXT)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("검색 준비 후 한 명만 남아도 팀원은 자료를 질문할 수 있다")
    void singleRemainingMemberCanRead() throws Exception {
        text(TEXT);
        ready();
        teamMembershipRepository.delete(teamMembershipRepository.findByTeamIdAndUserId(teamId, member).orElseThrow());
        teamMembershipRepository.delete(teamMembershipRepository.findByTeamIdAndUserId(teamId, colleague).orElseThrow());
        ask(leader).andExpect(status().isOk()).andExpect(jsonPath("$.answerable").value(true));
    }

    @Test
    @DisplayName("문서가 삭제되는 동안 끝난 인덱싱은 삭제 자료를 복원하지 않는다")
    void deletedDuringIndexing() throws Exception {
        var source = text(TEXT);
        doAnswer(
                        call -> {
                            deliverableCommandService.delete(leader, source.id(), 0L);
                            return vectors(call.getArgument(0));
                        })
                .when(openAiRagClient)
                .embed(anyList(), any());
        ragIndexWorker.processOne();
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_READY_SOURCES"));
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    @DisplayName("긴 제목 경로 때문에 모델 입력에 후보 하나도 담을 수 없으면 크기 오류로 안내한다")
    void oversizedContextIsExplicit() throws Exception {
        deliverableCommandService.createFileDeliverable(
                leader,
                teamId,
                new UploadDeliverableRequest(null, "큰 제목 경로", null),
                new MockMultipartFile(
                        "file",
                        "heading.md",
                        "text/markdown",
                        ("# " + "가".repeat(12000) + "\n\n" + TEXT)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ready();
        ask(leader)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("RAG_CONTEXT_TOO_LARGE"));
    }

    @Test
    @DisplayName("팀 삭제 동의 중에도 조회하고 실제 팀 삭제 후에는 자료와 준비 상태를 제공하지 않는다")
    void teamDeletionLifecycle() throws Exception {
        text(TEXT);
        ready();
        var request = teamDeletionService.createDeletionRequest(leader, teamId).response();
        ask(member).andExpect(status().isOk());
        for (UUID userId : List.of(leader, member, colleague))
            teamDeletionService.updateDeletionConsent(userId, request.id(), true);
        var current = teamDeletionService.getDeletionRequest(leader, teamId);
        teamDeletionService.deleteTeam(leader, teamId, current.id(), current.version());
        ask(leader)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mockMvc.perform(get(statusPath()).with(as(leader))).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("MD의 밑줄 제목을 경로로 제공하고 코드 블록의 제목 문법을 경로로 사용하지 않는다")
    void markdownSetextAndFences() throws Exception {
        deliverableCommandService.createFileDeliverable(
                leader,
                teamId,
                new UploadDeliverableRequest(null, "제목 문맥", null),
                new MockMultipartFile(
                        "file",
                        "setext.md",
                        "text/markdown",
                        ("행사\n====\n\n예산\n----\n\n````\n# 코드\n```\n# 코드2\n````\n\n" + TEXT)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ready();
        doAnswer(
                        call -> {
                            var sources =
                                    modelSources(call.getArgument(0));
                            for (var entry : sources.properties())
                                if (entry.getValue().path("content").asText().contains(TEXT))
                                    return ANSWER.replace("S1", entry.getKey());
                            throw new AssertionError("본문 근거 없음");
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        ask(leader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].headingPath[0]").value("행사"))
                .andExpect(jsonPath("$.references[0].headingPath[1]").value("예산"))
                .andExpect(jsonPath("$.references[0].headingPath.length()").value(2));
    }

    @Test
    @DisplayName("같은 절의 인접 문단과 코드 안의 빈 줄을 원문 그대로 인용할 수 있다")
    void contiguousParagraphAndCodeQuotes() throws Exception {
        String quote = "CREATE TABLE notes (\n\n  title VARCHAR(100)\n);";
        String normalized =
                "# 기록 정책\n\n문서 기준: v1\n\n## 저장 구조\n\n```sql\n"
                        + quote
                        + "\n```\n\n설명은 유지합니다.\n\n## 다른 절\n\n별개 내용입니다.";
        var source =
                deliverableCommandService.createFileDeliverable(
                        leader,
                        teamId,
                        new UploadDeliverableRequest(
                                null, "기록 정책", null),
                        new MockMultipartFile(
                                "file",
                                "policy.md",
                                "text/markdown",
                                ("\uFEFF" + normalized.replace("\n", "\r\n"))
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ready();
        String answer =
                jsonMapper.writeValueAsString(
                        Map.of(
                                "answers",
                                List.of(
                                        Map.of(
                                                "answer",
                                                "제목은 100자입니다.",
                                                "references",
                                                List.of(Map.of("sourceId", "S1", "quote", quote)))),
                                "unanswered",
                                List.of()));
        answerUsingQuote(quote, answer);
        String body =
                ask(member)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var reference = jsonMapper.readTree(body).path("references").get(0);
        String[] lines = normalized.split("\n", -1);
        assertThat(
                        String.join(
                                "\n",
                                Arrays.copyOfRange(
                                        lines,
                                        reference.path("startLine").asInt() - 1,
                                        reference.path("endLine").asInt())))
                .contains(quote);
    }

    @Test
    @DisplayName("크기 경계의 한글과 이모지를 손상시키지 않고 원문 구절을 제공한다")
    void longUnicodeSourceRemainsIntact() throws Exception {
        String content = "🙂".repeat(499) + "예산\n\n가" + "🙂".repeat(500) + "\n30만 원입니다.";
        text(content);
        ready();
        doAnswer(
                        call -> {
                            var sources = modelSources(call.getArgument(0));
                            for (var entry : sources.properties()) {
                                String chunk = entry.getValue().path("content").asString();
                                assertThat(chunk.length()).isLessThanOrEqualTo(700);
                                assertThat(content).contains(chunk);
                                assertThat(
                                                Character.isHighSurrogate(
                                                        chunk.charAt(chunk.length() - 1)))
                                        .isFalse();
                                assertThat(Character.isLowSurrogate(chunk.charAt(0))).isFalse();
                            }
                            for (var entry : sources.properties())
                                if (entry.getValue()
                                        .path("content")
                                        .asString()
                                        .contains("30만 원입니다."))
                                    return jsonMapper.writeValueAsString(
                                            Map.of(
                                                    "answers",
                                                    List.of(
                                                            Map.of(
                                                                    "answer",
                                                                    "30만 원입니다.",
                                                                    "references",
                                                                    List.of(
                                                                            Map.of(
                                                                                    "sourceId",
                                                                                    entry.getKey(),
                                                                                    "quote",
                                                                                    "30만 원입니다.")))),
                                                    "unanswered",
                                                    List.of()));
                            throw new AssertionError("등록한 원문 구절 없음");
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        ask(member).andExpect(status().isOk());
    }

    @Test
    @DisplayName("제목 문법이 있는 TEXT는 원문 인용과 절 제목 경로를 함께 제공한다")
    void structuredTextProvidesHeadingPath() throws Exception {
        var source = text("# 정책\n\n문서 기준: v1\n\n## 예산\n\n" + TEXT + "\n\n## 취소\n\n취소는 하루 전입니다.");
        ready();
        answerUsingQuote(TEXT, ANSWER);
        ask(member)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andExpect(jsonPath("$.references[0].headingPath[0]").value("정책"))
                .andExpect(jsonPath("$.references[0].quote").value(TEXT));
    }

    @Test
    @DisplayName("문서의 청크 상한을 넘으면 일부만 검색 가능하게 게시하지 않는다")
    void oversizedChunkCountIsNotPartiallyPublished() throws Exception {
        StringBuilder content = new StringBuilder();
        for (int index = 1; index <= 201; index++)
            content.append("## 절 ").append(index).append("\n\n각 절의 독립 정책입니다.\n\n");
        deliverableCommandService.createFileDeliverable(
                leader,
                teamId,
                new UploadDeliverableRequest(null, "많은 절", null),
                new MockMultipartFile(
                        "file",
                        "sections.md",
                        "text/markdown",
                        content.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ready();
        mockMvc.perform(get(statusPath()).with(as(leader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].failureCode").value("DOCUMENT_LIMIT_EXCEEDED"));
        ask(member)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("NO_READY_SOURCES"));
    }

    @Test
    @DisplayName("자료 관리자에게 검색부터 원본 다운로드까지 허용하고 변경된 버전과 댓글은 차단한다")
    void managerSourceAccessAndVersionContract() throws Exception {
        var source = deliverableCommandService.createFileDeliverable(leader, teamId, new UploadDeliverableRequest(null, "예산 파일", null),
                new MockMultipartFile("file", "budget.txt", "text/plain", TEXT.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ready();
        var body = ask(manager).andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value(TEXT))
                .andExpect(jsonPath("$.references[0].sourceId").value("S1"))
                .andExpect(jsonPath("$.references[0].deliverableId").value(source.id()))
                .andReturn().getResponse().getContentAsString();
        var reference = jsonMapper.readTree(body).path("references").get(0);
        String citedVersion = reference.path("deliverableVersion").asString();
        String originalPath = reference.path("sourceUrl").asString();
        String sourcePath = "/api/teams/" + teamId + "/rag/sources/" + source.id();
        mockMvc.perform(get(sourcePath).param("expectedVersion", citedVersion).with(as(manager))).andExpect(status().isOk());
        mockMvc.perform(get(originalPath).param("expectedVersion", citedVersion).with(as(manager))).andExpect(status().isOk());
        mockMvc.perform(get(statusPath()).with(as(manager))).andExpect(status().isOk());
        mockMvc.perform(get("/api/deliverables/{id}", source.id()).with(as(manager))).andExpect(status().isOk());
        var task = jdbcTemplate.queryForObject("""
                INSERT INTO tasks(team_id,title,description,weight,start_at,due_at,status,created_at,updated_at,last_activity_at)
                VALUES (?,'권한 확인','권한 확인',1,?,?,'TODO',?,?,?) RETURNING id
                """, Long.class, teamId, now(), now().plusDays(1), now(), now(), now());
        mockMvc.perform(get("/api/tasks/{id}/comments", task).with(as(manager))).andExpect(status().isForbidden());
        jdbcTemplate.update("UPDATE deliverables SET version=version+1 WHERE id=?", source.id());
        mockMvc.perform(get("/api/deliverables/{id}", source.id()).param("expectedVersion", citedVersion).with(as(manager)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
        mockMvc.perform(get(originalPath).param("expectedVersion", citedVersion).with(as(manager)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
        mockMvc.perform(get(sourcePath).param("expectedVersion", citedVersion).with(as(manager)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
        spaceMembershipRepository.delete(spaceMembershipRepository.findBySpaceIdAndUserId(spaceId, manager).orElseThrow());
        ask(manager).andExpect(status().isForbidden());
    }

    private DeliverableResponse text(String content) {
        return deliverableCommandService.createTextDeliverable(
                leader,
                teamId,
                new CreateDeliverableRequest(
                        null, "팀 자료", null, content));
    }

    private JsonNode modelSources(String body) {
        JsonNode input = jsonMapper.readTree(body);
        JsonNode sources = input.path("sources");
        for (var entry : sources.properties()) {
            ObjectNode source = (ObjectNode) entry.getValue();
            source.set("content", input.path("groups")
                    .path(source.path("groupId").asString()).path("content"));
        }
        return sources;
    }

    private void answerUsingQuote(String quote, String answer) {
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

    private void ready() {
        for (int count = 0; count < 100 && ragIndexWorker.processOne(); count++) {}
    }

    private List<float[]> vectors(List<String> texts) {
        return texts.stream().map(text -> vector(1)).toList();
    }

    private float[] vector(float value) {
        float[] vector = new float[512];
        vector[0] = value;
        return vector;
    }

    private org.springframework.test.web.servlet.ResultActions ask(UUID userId) throws Exception {
        return ask(userId, "예산?");
    }

    private org.springframework.test.web.servlet.ResultActions ask(UUID userId, String question)
            throws Exception {
        return mockMvc.perform(
                post(questionPath())
                        .with(as(userId))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", question))));
    }

    private String groundedAnswer(String quote, String answer) {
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

    private String questionPath() {
        return "/api/teams/" + teamId + "/rag/questions";
    }

    private String statusPath() {
        return "/api/teams/" + teamId + "/rag/index-status";
    }

    private RequestPostProcessor as(UUID userId) {
        return authentication(
                new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of()));
    }

    private UUID user() {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", "팀원")).id();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(instant.get(), ZoneOffset.ofHours(9));
    }

    private void advance(long seconds) {
        instant.updateAndGet(value -> value.plusSeconds(seconds));
    }
}
