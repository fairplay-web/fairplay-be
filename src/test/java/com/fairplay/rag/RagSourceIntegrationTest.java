package com.fairplay.rag;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.service.RagIndexWorker;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import tools.jackson.databind.json.JsonMapper;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SpringBootTest(properties = {"app.rag.enabled=true", "app.rag.openai-api-key=test-key"})
@AutoConfigureMockMvc
class RagSourceIntegrationTest extends PostgresIntegrationTest {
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
    @Autowired DeliverableRepository deliverableRepository;
    @Autowired RagProperties ragProperties;
    @Autowired RagIndexWorker ragIndexWorker;
    @MockitoBean OpenAiRagClient openAiRagClient;
    @MockitoBean Clock clock;
    @MockitoSpyBean LocalFileStore localFileStore;
    UUID manager, leader, member, pending;
    long teamId, spaceId;
    LocalDateTime now = LocalDateTime.of(2026, 10, 24, 12, 0);

    @BeforeEach
    void prepare() {
        doAnswer(call -> {
            var groups = jsonMapper.readTree((String) call.getArgument(2)).path("groups");
            return jsonMapper.writeValueAsString(Map.of("groupIds",
                    groups.properties().stream().limit(5).map(Map.Entry::getKey).toList()));
        }).when(openAiRagClient).rerank(anyString(), anyString(), anyString(), any());
        when(clock.instant()).thenReturn(Instant.parse("2026-10-24T03:00:00Z"));
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        ragProperties.setEnabled(true);
        ragProperties.setOpenaiApiKey("test-key");
        manager = user();
        leader = user();
        member = user();
        pending = user();
        var space = spaceService.createSpace(manager, "원문 계약", null, now.minusDays(1), now.plusDays(30));
        spaceId = space.getId();
        spaceService.updateTeamBuildingPeriod(
                manager, spaceId, now.minusHours(1), now.plusDays(1), space.getVersion());
        for (UUID id : List.of(leader, member, pending))
            spaceMembershipRepository.save(new SpaceMembership(spaceId, id, SpaceMemberRole.USER));
        teamId = teamService.createTeam(leader, spaceId, "원문 팀").id();
        teamApplicationService.decideApplication(
                leader, teamApplicationService.apply(member, teamId).getId(), TeamMembershipStatus.APPROVED);
        teamApplicationService.apply(pending, teamId);
        forbidModelCalls();
    }

    @Test
    @DisplayName("TEXT 원문은 BOM과 줄바꿈만 정규화하고 빈 줄과 공백을 보존해 전체 반환한다")
    void completeTextPreservesLines() throws Exception {
        var source = text("\uFEFF# 정책\r\n\r\n  게시글 유지\r끝\n\n");
        read(member, source.id(), 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.teamId").value(teamId))
                .andExpect(jsonPath("$.deliverableId").value(source.id()))
                .andExpect(jsonPath("$.deliverableVersion").value(0))
                .andExpect(jsonPath("$.title").value("자료"))
                .andExpect(jsonPath("$.type").value("TEXT"))
                .andExpect(jsonPath("$.content").value("# 정책\n\n  게시글 유지\n끝\n\n"))
                .andExpect(jsonPath("$.fileKey").doesNotExist());
    }

    @Test
    @DisplayName("TXT와 MD 파일을 정규화한 전체 텍스트로 조회하며 청크 수 제한으로 자르지 않는다")
    void completeFilesPreserveLines() throws Exception {
        for (String filename : List.of("note.txt", "note.MD")) {
            String normalized = "# 정책\n\n" + "본문\n\n".repeat(201) + "\t끝\n";
            var source = upload(filename, "\uFEFF" + normalized.replace("\n", "\r\n"));
            read(member, source.id(), 0)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.type").value("FILE"))
                    .andExpect(jsonPath("$.content").value(normalized));
        }
    }

    @Test
    @DisplayName("비활성·키 미설정·준비 전에도 현재 원문을 조회하고 한 명만 남은 팀도 허용한다")
    void sourceReadIsIndependentOfRagExecution() throws Exception {
        var source = text("원문");
        ragProperties.setEnabled(false);
        ragProperties.setOpenaiApiKey("");
        teamMembershipRepository.delete(teamMembershipRepository.findByTeamIdAndUserId(teamId, member).orElseThrow());
        read(leader, source.id(), 0).andExpect(status().isOk());
    }

    @Test
    @DisplayName("검색 준비가 실패한 자료도 유효한 원문은 조회할 수 있다")
    void failedIndexDoesNotBlockSourceRead() throws Exception {
        var source = upload("note.md", "조회 가능한 원문");
        doThrow(RagProviderFailure.invalid()).when(openAiRagClient).embed(anyList(), any());
        ragIndexWorker.processOne();
        mockMvc.perform(get("/api/teams/" + teamId + "/rag/index-status").with(as(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("FAILED"));
        forbidModelCalls();
        read(member, source.id(), 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("조회 가능한 원문"));
    }

    @Test
    @DisplayName("현재 승인 팀원과 스페이스 관리자가 원문을 조회한다")
    void sourcePermissions() throws Exception {
        var source = text("원문");
        mockMvc.perform(get(path(source.id())).param("expectedVersion", "0"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        for (UUID id : List.of(pending, user()))
            read(id, source.id(), 0)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        teamMembershipRepository.save(
                new TeamMembership(teamId, spaceId, manager, TeamMembershipStatus.APPROVED, now));
        read(manager, source.id(), 0).andExpect(status().isOk());
    }

    @Test
    @DisplayName("팀·자료는 양수이고 버전은 필수인 음이 아닌 정수여야 한다")
    void invalidSourceInputs() throws Exception {
        var source = text("원문");
        mockMvc.perform(get(path(source.id())).with(as(leader)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        for (String version : List.of("-1", "1.5", "abc", "9223372036854775808"))
            mockMvc.perform(get(path(source.id())).with(as(leader)).param("expectedVersion", version))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        for (String invalidPath :
                List.of(
                        "/api/teams/0/rag/sources/1",
                        "/api/teams/-1/rag/sources/1",
                        path(0),
                        path(-1)))
            mockMvc.perform(get(invalidPath).with(as(leader)).param("expectedVersion", "0"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    @DisplayName("없는 팀·자료와 다른 팀 소속 자료를 구분하며 타팀 자료 내용은 제공하지 않는다")
    void missingAndForeignSources() throws Exception {
        mockMvc.perform(
                        get("/api/teams/999999999/rag/sources/1")
                                .with(as(leader))
                                .param("expectedVersion", "0"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        read(leader, 999999999, 0)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DELIVERABLE_NOT_FOUND"));
        UUID otherLeader = user();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, otherLeader, SpaceMemberRole.USER));
        long otherTeam = teamService.createTeam(otherLeader, spaceId, "다른 팀").id();
        var foreign =
                deliverableCommandService.createTextDeliverable(
                        otherLeader,
                        otherTeam,
                        new CreateDeliverableRequest(
                                null, "비공개", null, "다른 팀 본문"));
        read(leader, foreign.id(), 0)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DELIVERABLE_NOT_FOUND"))
                .andExpect(jsonPath("$.content").doesNotExist());
    }

    @Test
    @DisplayName("원문이나 제목 수정 뒤 과거·미래 버전은 충돌이며 현재 버전만 반환한다")
    void sourceVersionConflict() throws Exception {
        var source = text("처음 내용");
        read(leader, source.id(), 1).andExpect(status().isConflict());
        var update =
                jsonMapper.convertValue(
                        Map.of("expectedVersion", 0, "title", "수정 제목", "text", "수정 내용"),
                        UpdateDeliverableRequest.class);
        deliverableCommandService.update(leader, source.id(), update, null);
        read(leader, source.id(), 0)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
        read(member, source.id(), 1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliverableVersion").value(1))
                .andExpect(jsonPath("$.title").value("수정 제목"))
                .andExpect(jsonPath("$.content").value("수정 내용"));
        deliverableCommandService.delete(leader, source.id(), 1L);
        read(member, source.id(), 1)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DELIVERABLE_NOT_FOUND"));
    }

    @Test
    @DisplayName("미지원 파일은 텍스트 원문으로 제공하지 않는다")
    void unsupportedSource() throws Exception {
        var source = upload("note.pptx", "PK\u0003\u0004");
        read(leader, source.id(), 0)
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_UNSUPPORTED"));
    }

    @Test
    @DisplayName("최대 문자 수까지 전체 원문을 허용하고 초과하면 자르지 않고 크기 오류로 응답한다")
    void sourceSizeLimit() throws Exception {
        var boundary = upload("boundary.txt", "가".repeat(100_000));
        read(leader, boundary.id(), 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("가".repeat(100_000)));
        for (String content : List.of("가".repeat(100_001), "a".repeat(1024 * 1024 + 1))) {
            var oversized = upload("large.txt", content);
            read(leader, oversized.id(), 0)
                    .andExpect(status().isPayloadTooLarge())
                    .andExpect(jsonPath("$.code").value("RAG_SOURCE_TOO_LARGE"));
        }
    }

    @Test
    @DisplayName("빈 정규화 원문과 손상된 UTF8 파일은 읽기 오류이고 실제 파일이 없으면 파일 없음이다")
    void unreadableAndMissingSource() throws Exception {
        var empty = upload("blank.txt", "\uFEFF\r\n\t");
        read(leader, empty.id(), 0)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_UNREADABLE"));
        var damaged = upload("damaged.txt", "정상 업로드");
        String fileKey = deliverableRepository.findById(damaged.id()).orElseThrow().getFileKey();
        Files.write(storageRoot.resolve(fileKey), new byte[] {(byte) 0xc3, 0x28});
        read(leader, damaged.id(), 0)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_UNREADABLE"));
        Files.delete(storageRoot.resolve(fileKey));
        read(leader, damaged.id(), 0)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DELIVERABLE_FILE_NOT_FOUND"));
    }

    @Test
    @DisplayName("파일을 읽는 동안 원문이 바뀌면 이전 버전을 반환하지 않는다")
    void sourceChangedDuringRead() throws Exception {
        var source = upload("note.md", "기존 내용");
        duringFileRead(
                () ->
                        deliverableCommandService.update(
                                leader,
                                source.id(),
                                jsonMapper.convertValue(
                                        Map.of("expectedVersion", 0, "title", "수정 제목"),
                                        UpdateDeliverableRequest.class),
                                null));
        read(member, source.id(), 0)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
    }

    @Test
    @DisplayName("파일을 읽는 동안 자료가 삭제되면 읽어둔 원문도 반환하지 않는다")
    void sourceDeletedDuringRead() throws Exception {
        var source = upload("note.txt", "기존 내용");
        duringFileRead(() -> deliverableCommandService.delete(leader, source.id(), 0L));
        read(member, source.id(), 0)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
    }

    @Test
    @DisplayName("자료 변경과 파일 읽기 실패가 겹치면 파일 없음 대신 버전 충돌을 안내한다")
    void sourceChangeTakesPriorityOverFileReadFailure() throws Exception {
        var source = upload("note.txt", "기존 내용");
        doAnswer(
                        call -> {
                            deliverableCommandService.update(
                                    leader,
                                    source.id(),
                                    jsonMapper.convertValue(
                                            Map.of("expectedVersion", 0, "title", "수정 제목"),
                                            UpdateDeliverableRequest.class),
                                    null);
                            throw DeliverableException.fileNotFound();
                        })
                .when(localFileStore)
                .open(anyString());
        read(member, source.id(), 0)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RAG_SOURCE_CHANGED"));
    }

    @Test
    @DisplayName("파일을 읽는 동안 탈퇴하면 읽어둔 원문을 공개하지 않는다")
    void membershipLostDuringRead() throws Exception {
        var source = upload("note.txt", "비공개 내용");
        duringFileRead(
                () ->
                        teamMembershipRepository.delete(
                                teamMembershipRepository.findByTeamIdAndUserId(teamId, member).orElseThrow()));
        read(member, source.id(), 0)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    @DisplayName("정규화 원문에서 질문 응답의 줄 범위와 인용문을 그대로 찾을 수 있다")
    void referenceLinesMatchWholeSource() throws Exception {
        var source = upload("note.md", "\uFEFF# 정책\r\n\r\n## 예산\r\n전체 예산은 30만 원입니다.\r\n\r\n끝\r\n");
        doAnswer(
                        call ->
                                call.<List<String>>getArgument(0).stream()
                                        .map(
                                                text -> {
                                                    float[] vector = new float[512];
                                                    vector[0] = 1;
                                                    return vector;
                                                })
                                        .toList())
                .when(openAiRagClient)
                .embed(anyList(), any());
        while (ragIndexWorker.processOne()) {}
        doAnswer(
                        call -> {
                            var input = jsonMapper.readTree((String) call.getArgument(0));
                            var sources = input.path("sources");
                            for (var entry : sources.properties())
                                if (input.path("groups")
                                        .path(entry.getValue().path("groupId").asString())
                                        .path("content")
                                        .asString()
                                        .contains("전체 예산은 30만 원입니다."))
                                    return jsonMapper.writeValueAsString(
                                            Map.of(
                                                    "answers",
                                                    List.of(
                                                            Map.of(
                                                                    "answer",
                                                                    "전체 예산은 30만 원입니다.",
                                                                    "references",
                                                                    List.of(
                                                                            Map.of(
                                                                                    "sourceId",
                                                                                    entry.getKey(),
                                                                                    "quote",
                                                                                    "전체 예산은 30만"
                                                                                        + " 원입니다.")))),
                                                    "unanswered",
                                                    List.of()));
                            throw new AssertionError("등록한 원문 구절이 전달되지 않음");
                        })
                .when(openAiRagClient)
                .answer(anyString(), any());
        var answer =
                mockMvc.perform(
                                post("/api/teams/" + teamId + "/rag/questions")
                                        .with(as(member))
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content("{\"question\":\"예산?\"}"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var reference = jsonMapper.readTree(answer).path("references").get(0);
        forbidModelCalls();
        String body =
                read(member, source.id(), reference.path("deliverableVersion").asLong())
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String[] lines = jsonMapper.readTree(body).path("content").asString().split("\n", -1);
        String section =
                String.join(
                        "\n",
                        Arrays.copyOfRange(
                                lines,
                                reference.path("startLine").asInt() - 1,
                                reference.path("endLine").asInt()));
        assertThat(section).contains(reference.path("quote").asString());
        assertThat(lines).hasSize(7);
    }

    private void duringFileRead(Runnable change) throws IOException {
        doAnswer(
                        call ->
                                new FilterInputStream((InputStream) call.callRealMethod()) {
                                    private boolean hasChanged;

                                    @Override
                                    public int read(byte[] bytes, int offset, int length) throws IOException {
                                        if (!hasChanged) {
                                            hasChanged = true;
                                            change.run();
                                        }
                                        return super.read(bytes, offset, length);
                                    }
                                })
                .when(localFileStore)
                .open(anyString());
    }

    private void forbidModelCalls() {
        doThrow(new AssertionError("원문 조회는 모델을 호출하지 않는다")).when(openAiRagClient).embed(anyList(), any());
        doThrow(new AssertionError("원문 조회는 모델을 호출하지 않는다")).when(openAiRagClient).answer(anyString(), any());
    }

    private DeliverableResponse text(String content) {
        return deliverableCommandService.createTextDeliverable(
                leader,
                teamId,
                new CreateDeliverableRequest(null, "자료", null, content));
    }

    private DeliverableResponse upload(String filename, String content) {
        return deliverableCommandService.createFileDeliverable(
                leader,
                teamId,
                new UploadDeliverableRequest(null, "자료", null),
                new MockMultipartFile(
                        "file",
                        filename,
                        "application/octet-stream",
                        content.getBytes(StandardCharsets.UTF_8)));
    }

    private ResultActions read(UUID userId, long deliverableId, long version) throws Exception {
        return mockMvc.perform(
                get(path(deliverableId))
                        .with(as(userId))
                        .param("expectedVersion", Long.toString(version)));
    }

    private String path(long deliverableId) {
        return "/api/teams/" + teamId + "/rag/sources/" + deliverableId;
    }

    private RequestPostProcessor as(UUID userId) {
        return authentication(
                new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of()));
    }

    private UUID user() {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", "팀원")).id();
    }
}
