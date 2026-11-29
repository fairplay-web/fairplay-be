package com.fairplay.rag;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.deliverable.dto.*;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.service.RagQuestionService;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@DisplayName("자료 질문과 답변·출처 계약")
class RagQuestionIntegrationTest extends RagIntegrationTestSupport {
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired RagQuestionService ragQuestionService;
    @Autowired TeamMembershipRepository teamMembershipRepository;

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
    @DisplayName("검색 준비 후 한 명만 남아도 팀원은 자료를 질문할 수 있다")
    void singleRemainingMemberCanRead() throws Exception {
        text(TEXT);
        ready();
        teamMembershipRepository.delete(teamMembershipRepository.findByTeamIdAndUserId(teamId, member).orElseThrow());
        teamMembershipRepository.delete(teamMembershipRepository.findByTeamIdAndUserId(teamId, colleague).orElseThrow());
        ask(leader).andExpect(status().isOk()).andExpect(jsonPath("$.answerable").value(true));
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
}
