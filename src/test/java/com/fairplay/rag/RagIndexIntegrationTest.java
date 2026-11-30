package com.fairplay.rag;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.deliverable.dto.*;
import com.fairplay.deliverable.service.DeliverableQueryService;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.repository.RagChunkRepository;
import com.fairplay.rag.service.RagDocumentReader;
import com.fairplay.rag.service.RagIndexService;
import com.fairplay.rag.service.RagKeywordIndexService;
import com.fairplay.rag.service.RagKoreanKeywords;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@DisplayName("자료 색인과 복구 계약")
class RagIndexIntegrationTest extends RagIntegrationTestSupport {
    @MockitoSpyBean RagKoreanKeywords ragKoreanKeywords;
    @MockitoSpyBean(name = "ragIndexTimeoutScheduler") ThreadPoolTaskScheduler ragIndexTimeoutScheduler;
    @MockitoSpyBean RagDocumentReader ragDocumentReader;
    @MockitoSpyBean RagChunkRepository ragChunkRepository;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @Autowired RagKeywordIndexService ragKeywordIndexService;
    @Autowired RagIndexService ragIndexService;
    @Autowired DeliverableQueryService deliverableQueryService;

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
                .andExpect(jsonPath("$.teamId").value(teamId))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.readyCount").value(1))
                .andExpect(jsonPath("$.preparingCount").value(1))
                .andExpect(jsonPath("$.failedCount").value(0))
                .andExpect(jsonPath("$.unsupportedCount").value(1))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].status").value("UNSUPPORTED"))
                .andExpect(jsonPath("$.items[0].deliverableVersion").value(0))
                .andExpect(jsonPath("$.items[0].failureCode").isEmpty());
        mockMvc.perform(get(statusPath()).with(as(member)).param("page", "2147483647").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.readyCount").value(1))
                .andExpect(jsonPath("$.preparingCount").value(1))
                .andExpect(jsonPath("$.unsupportedCount").value(1));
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
}
