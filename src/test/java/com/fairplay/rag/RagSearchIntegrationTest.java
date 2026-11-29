package com.fairplay.rag;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.deliverable.dto.*;
import com.fairplay.rag.dto.RagContentGroup;
import com.fairplay.rag.repository.RagSearchRepository;
import com.fairplay.rag.service.RagPrompt;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;

import tools.jackson.databind.JsonNode;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@DisplayName("자료 검색과 후보 선정 계약")
class RagSearchIntegrationTest extends RagIntegrationTestSupport {
    @Autowired RagPrompt ragPrompt;
    @Autowired RagSearchRepository ragSearchRepository;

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
}
