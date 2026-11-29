package com.fairplay.deliverable;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.dashboard.service.ManagerDashboardMemberQueryService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.DeliverableSearchRequest;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.deliverable.service.DeliverableQueryService;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.deliverable.storage.FilePreparationService;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceMembershipRemovalService;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamService;
import com.fairplay.team.service.TeamLeaveService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class DeliverableIntegrationTest extends PostgresIntegrationTest {
    private static final DeliverableSearchRequest DEFAULT_SEARCH =
            new DeliverableSearchRequest(null, null, null, null, null);
    private static final Instant NOW = Instant.parse("2026-10-03T12:00:00Z");
    private static final Path ROOT = temporaryDirectory();
    @DynamicPropertySource static void storage(DynamicPropertyRegistry r) { r.add("app.deliverables.storage-root", () -> ROOT.toString()); }
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TeamLeaveService teamLeaveService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired TaskRepository taskRepository;
    @Autowired TeamRepository teamRepository;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired DeliverableQueryService deliverableQueryService;
    @Autowired ManagerDashboardMemberQueryService managerDashboardMemberQueryService;
    @Autowired SpaceMembershipRemovalService spaceMembershipRemovalService;
    @Autowired DeliverableRepository deliverableRepository;
    @Autowired FilePreparationService filePreparationService;
    @Autowired FileCleanupService fileCleanupService;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @MockitoBean Clock clock;
    @MockitoSpyBean LocalFileStore localFileStore;
    private Fixture f;

    @BeforeEach void fixture() {
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9)); when(clock.instant()).thenReturn(NOW);
        UUID manager = user("manager"), leader = user("leader"), member = user("member"), other = user("other"), pending = user("pending"), outsider = user("outsider");
        var space = spaceService.createSpace(manager, "공간", null, at("2026-11-01T09:00:00"), at("2026-12-01T09:00:00"));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), at("2026-10-02T09:00:00"), at("2026-10-04T09:00:00"), 0L);
        for (UUID id : List.of(leader, member, other, pending, outsider)) spaceMembershipRepository.save(new SpaceMembership(space.getId(), id, SpaceMemberRole.USER));
        var team = teamService.createTeam(leader, space.getId(), "팀");
        teamMembershipRepository.save(new TeamMembership(team.id(), space.getId(), member, TeamMembershipStatus.APPROVED));
        teamMembershipRepository.save(new TeamMembership(team.id(), space.getId(), other, TeamMembershipStatus.APPROVED));
        teamMembershipRepository.save(new TeamMembership(team.id(), space.getId(), pending, TeamMembershipStatus.PENDING));
        var another = teamService.createTeam(outsider, space.getId(), "다른 팀");
        f = new Fixture(team.id(), another.id(), manager, leader, member, other, pending, outsider);
    }

    @Test @DisplayName("TEXT 등록·목록은 같은 DTO로 반환하고 MANAGER는 조회만 허용한다")
    void createsAndListsWithReadOnlyManager() throws Exception {
        var d = create(f.member, null, "기획", "내용");
        assertThat(d.version()).isZero(); assertThat(d.file()).isNull(); assertThat(d.authorId()).isEqualTo(f.member);
        mockMvc.perform(get("/api/teams/"+f.team+"/deliverables").with(as(f.manager)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(d.id())).andExpect(jsonPath("$[0].file").isEmpty());
        for (UUID user : List.of(f.pending, f.outsider)) {
            code(() -> deliverableQueryService.getDeliverables(user, f.team, null, 0, 20, DEFAULT_SEARCH), "FORBIDDEN");
        }
        code(() -> create(f.manager, null, "거절", "내용"), "FORBIDDEN");
        code(() -> deliverableCommandService.update(f.manager, d.id(), patchDto("{\"expectedVersion\":0,\"title\":\"거절\"}"), null), "FORBIDDEN");
        mockMvc.perform(get("/api/teams/"+f.team+"/deliverables")).andExpect(status().isUnauthorized());

    }

    @Test @DisplayName("산출물은 명세의 응답 필드를 반환하고 미지원 유형·파일 형식을 거절한다")
    void validatesResponseFieldsAndAllowedFormats() throws Exception {
        var deliverable = create(f.member, null, "텍스트", "내용");
        var response = mockMvc.perform(get("/api/teams/"+f.team+"/deliverables").with(as(f.member)))
                .andExpect(jsonPath("$[0].text").value("내용")).andReturn();
        var responseBody = jsonMapper.readTree(response.getResponse().getContentAsString()).get(0);
        assertThat(responseBody.properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                "id", "teamId", "taskId", "authorId", "title", "description", "type", "text",
                "version", "createdAt", "updatedAt", "file");
        mockMvc.perform(post("/api/teams/"+f.team+"/deliverables").with(as(f.member)).with(csrf().asHeader())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"자료\",\"type\":\"UNKNOWN\",\"text\":\"내용\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE deliverables SET type='UNKNOWN' WHERE id=?", deliverable.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        var file = upload(f.member, null, text("result.txt", "파일 내용"));
        for (String filename : List.of("result.png", "result.hwp", "result.hwpx")) {
            assertThatThrownBy(() -> jdbcTemplate.update("UPDATE deliverables SET original_filename=? WHERE id=?", filename, file.id()))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(deliverableRepository.findById(deliverable.id()).orElseThrow().getText()).isEqualTo("내용");
    }

    @Test @DisplayName("연결 자료는 공동 담당자가 수정·삭제하고 최초 등록자를 유지한다")
    void sharedAssigneesManageLinked() {
        var task = task(f.member, f.other);
        var d = create(f.member, task.id(), "결과", "원본");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        var updated = deliverableCommandService.update(f.other, d.id(), patchDto("{\"expectedVersion\":0,\"text\":\"공동 수정\"}"), null);
        assertThat(updated.authorId()).isEqualTo(f.member); assertThat(updated.version()).isEqualTo(1);
        var detail = taskQueryService.getTask(f.member, task.id());
        assertThat(detail.deliverableSummary()).hasSize(1); assertThat(detail.task().version()).isEqualTo(2);
        assertThat(detail.task().lastActivityAt().toInstant(ZoneOffset.ofHours(9))).isEqualTo(NOW.plusSeconds(60));
        code(() -> deliverableCommandService.update(f.leader, d.id(), patchDto("{\"expectedVersion\":1,\"title\":\"리더\"}"), null), "FORBIDDEN");
        deliverableCommandService.delete(f.other, d.id(), 1L);
        assertThat(taskQueryService.getTask(f.member, task.id()).deliverableSummary()).isEmpty();
        assertThat(taskQueryService.getTask(f.member, task.id()).task().version()).isEqualTo(3);
    }

    @Test @DisplayName("등록자가 담당 배분에서 제외되면 산출물 수정·삭제 권한도 잃는다")
    void formerAuthorLosesWriteRights() {
        var task = task(f.member, f.other); var d = create(f.member, task.id(), "결과", "내용");
        taskCommandService.updateTask(f.member, task.id(), new UpdateTaskRequest(1L, null, null, null, null, null, null,
                List.of(new TaskAssigneeRequest(f.other, 100)), null));
        code(() -> deliverableCommandService.update(f.member, d.id(), patchDto("{\"expectedVersion\":0,\"title\":\"수정\"}"), null), "FORBIDDEN");
        code(() -> deliverableCommandService.delete(f.member, d.id(), 0L), "FORBIDDEN");
        deliverableCommandService.delete(f.other, d.id(), 0L);
    }

    @Test @DisplayName("미연결 자료는 일반 팀원과 리더 모두 전체 필드를 수정·삭제하고 최초 등록자를 유지한다")
    void unlinkedPermissions() {
        var d = create(f.member, null, "제목", "원본");
        var updated = deliverableCommandService.update(f.other, d.id(), patchDto("""
                {"expectedVersion":0,"title":"공동 수정","description":"새 설명","text":"새 본문"}
                """), null);
        assertThat(updated.title()).isEqualTo("공동 수정");
        assertThat(updated.description()).isEqualTo("새 설명");
        assertThat(updated.text()).isEqualTo("새 본문");
        assertThat(updated.authorId()).isEqualTo(f.member);
        assertThat(updated.taskId()).isNull();
        assertThat(updated.version()).isEqualTo(1);
        code(() -> deliverableCommandService.delete(f.leader, d.id(), 0L), "VERSION_CONFLICT");
        var cleared = deliverableCommandService.update(f.leader, d.id(), patchDto("{\"expectedVersion\":1,\"description\":null}"), null);
        assertThat(cleared.description()).isNull();
        assertThat(cleared.authorId()).isEqualTo(f.member);
        deliverableCommandService.delete(f.other, d.id(), 2L);
        assertThat(deliverableRepository.existsById(d.id())).isFalse();
        var another = create(f.member, null, "리더 삭제", "내용");
        deliverableCommandService.delete(f.leader, another.id(), 0L);
        assertThat(deliverableRepository.existsById(another.id())).isFalse();
    }

    @Test @DisplayName("비등록 일반 팀원은 공용 FILE을 교체·삭제하고 이전 파일과 정리 큐를 정상 회수한다")
    void unlinkedFileSharedManagement() throws Exception {
        var original = upload(f.member, null, text("old.txt", "원본"));
        String oldKey = deliverableRepository.findById(original.id()).orElseThrow().getFileKey();
        var replaced = deliverableCommandService.update(f.other, original.id(), patchDto("""
                {"expectedVersion":0,"title":"교체","description":null}
                """), text("new.md", "# 공동 교체"));
        assertThat(replaced.authorId()).isEqualTo(f.member);
        assertThat(replaced.version()).isEqualTo(1);
        assertThat(replaced.file().originalFilename()).isEqualTo("new.md");
        assertThat(replaced.description()).isNull();
        try (var stream = deliverableQueryService.downloadDeliverableFile(f.leader, original.id(), null).stream()) {
            assertThat(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("# 공동 교체");
        }
        fileCleanupService.processDueFileCleanupJobs();
        assertThat(localFileStore.exists(oldKey)).isFalse();
        String newKey = deliverableRepository.findById(original.id()).orElseThrow().getFileKey();
        deliverableCommandService.delete(f.other, original.id(), 1L);
        fileCleanupService.processDueFileCleanupJobs();
        assertThat(deliverableRepository.existsById(original.id())).isFalse();
        assertThat(localFileStore.exists(newKey)).isFalse();
        assertThat(jobCount()).isZero();
    }

    @Test @DisplayName("대기·거절·다른 팀·탈퇴 등록자·관리자 단독은 공용 자료 수정·파일 교체·삭제 권한이 없다")
    void unlinkedWritesRequireCurrentApproval() throws Exception {
        var common = create(f.member, null, "공용", "원본");
        var file = upload(f.member, null, text("original.txt", "원본 파일"));
        UUID rejected = user("rejected");
        Long spaceId = teamRepository.findById(f.team).orElseThrow().getSpaceId();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, rejected, SpaceMemberRole.USER));
        teamMembershipRepository.save(new TeamMembership(f.team, spaceId, rejected, TeamMembershipStatus.REJECTED));
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?", f.team, f.member);
        for (UUID userId : List.of(f.pending, rejected, f.outsider, f.member, f.manager)) {
            mockMvc.perform(patch("/api/deliverables/{id}", common.id()).with(as(userId)).with(csrf().asHeader())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"text\":\"차단\"}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            mockMvc.perform(delete("/api/deliverables/{id}", common.id()).param("expectedVersion", "0")
                            .with(as(userId)).with(csrf().asHeader()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            code(() -> deliverableCommandService.update(userId, file.id(), patchDto("{\"expectedVersion\":0}"), text("new.txt", "차단")), "FORBIDDEN");
            code(() -> deliverableCommandService.delete(userId, file.id(), 0L), "FORBIDDEN");
        }
        assertThat(deliverableRepository.findById(common.id()).orElseThrow().getText()).isEqualTo("원본");
        assertThat(deliverableRepository.findById(common.id()).orElseThrow().getVersion()).isZero();
        assertThat(deliverableRepository.findById(file.id()).orElseThrow().getVersion()).isZero();
        assertThat(jobCount()).isZero();
    }

    @Test @DisplayName("최초 등록자가 떠난 1인 팀도 남은 승인 팀원이 공용 자료를 관리한다")
    void singleRemainingMemberCanManageCommonDeliverables() {
        var common = create(f.member, null, "공용", "원본");
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id<>?", f.team, f.leader);
        var updated = deliverableCommandService.update(f.leader, common.id(), patchDto("{\"expectedVersion\":0,\"text\":\"유지보수\"}"), null);
        assertThat(updated.authorId()).isEqualTo(f.member);
        assertThat(updated.text()).isEqualTo("유지보수");
        var created = create(f.leader, null, "새 공용", "내용");
        deliverableCommandService.delete(f.leader, updated.id(), updated.version());
        deliverableCommandService.delete(f.leader, created.id(), created.version());
        assertThat(deliverableRepository.count()).isZero();
    }

    @Test
    @DisplayName("1인 팀의 연결 자료는 생성·수정을 거절하지만 기존 담당자의 삭제는 허용한다")
    void singleRemainingAssigneeCanDeleteButCannotCreateOrUpdateLinkedDeliverable() {
        // given
        var task = task(f.leader);
        var linked = create(f.leader, task.id(), "연결 자료", "원본");
        teamLeaveService.leaveTeam(f.member, f.team, null, null);
        teamLeaveService.leaveTeam(f.other, f.team, null, null);
        var taskBeforeDelete = taskQueryService.getTask(f.leader, task.id()).task();

        // when
        code(() -> create(f.leader, task.id(), "추가 자료", "내용"), "INSUFFICIENT_TEAM_MEMBERS");
        code(() -> deliverableCommandService.update(f.leader, linked.id(),
                patchDto("{\"expectedVersion\":0,\"text\":\"변경\"}"), null), "INSUFFICIENT_TEAM_MEMBERS");
        var preserved = deliverableRepository.findById(linked.id()).orElseThrow();
        assertThat(preserved.getText()).isEqualTo("원본");
        assertThat(preserved.getVersion()).isEqualTo(linked.version());
        deliverableCommandService.delete(f.leader, linked.id(), linked.version());

        // then
        assertThat(deliverableRepository.findById(linked.id())).isEmpty();
        var taskAfterDelete = taskQueryService.getTask(f.leader, task.id());
        assertThat(taskAfterDelete.deliverableSummary()).isEmpty();
        assertThat(taskAfterDelete.task().version()).isEqualTo(taskBeforeDelete.version() + 1);
    }

    @Test @DisplayName("공용 TEXT·FILE 등록자를 관리자가 제거해도 자료를 보존하고 남은 일반 팀원이 관리한다")
    void commonDeliverablesRemainManageableAfterAuthorRemoval() throws Exception {
        // given
        var common = create(f.member, null, "공용", "원본");
        var file = upload(f.member, null, text("original.txt", "원본 파일"));
        Long spaceId = teamRepository.findById(f.team).orElseThrow().getSpaceId();
        var before = deliverableQueryService.getDeliverables(f.leader, f.team, null, 0, 20, DEFAULT_SEARCH);
        String fileKey = deliverableRepository.findById(file.id()).orElseThrow().getFileKey();

        // when
        assertThat(managerDashboardMemberQueryService.getMembers(f.manager, spaceId)).filteredOn(row -> row.userId().equals(f.member))
                .singleElement().satisfies(row -> assertThat(row.canRemove()).isTrue());
        spaceMembershipRemovalService.removeMember(f.manager, spaceId, f.member);

        // then
        assertThat(deliverableQueryService.getDeliverables(f.other, f.team, null, 0, 20, DEFAULT_SEARCH)).isEqualTo(before);
        assertThat(localFileStore.exists(fileKey)).isTrue();
        assertThat(jobCount()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Integer.class, f.member)).isOne();
        code(() -> deliverableQueryService.getDeliverables(f.member, f.team, null, 0, 20, DEFAULT_SEARCH), "FORBIDDEN");
        code(() -> deliverableQueryService.downloadDeliverableFile(f.member, file.id(), null), "FORBIDDEN");
        code(() -> deliverableCommandService.delete(f.member, common.id(), 0L), "FORBIDDEN");
        var updated = deliverableCommandService.update(f.other, common.id(), patchDto("{\"expectedVersion\":0,\"text\":\"공동 관리\"}"), null);
        var replaced = deliverableCommandService.update(f.other, file.id(), patchDto("{\"expectedVersion\":0}"), text("new.txt", "교체 파일"));
        assertThat(updated.authorId()).isEqualTo(f.member);
        assertThat(replaced.authorId()).isEqualTo(f.member);
        try (var stream = deliverableQueryService.downloadDeliverableFile(f.other, file.id(), null).stream()) {
            assertThat(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("교체 파일");
        }
        deliverableCommandService.delete(f.other, common.id(), updated.version());
        deliverableCommandService.delete(f.other, file.id(), replaced.version());
        fileCleanupService.processDueFileCleanupJobs();
        assertThat(deliverableRepository.count()).isZero();
        assertThat(localFileStore.exists(fileKey)).isFalse();
        assertThat(jobCount()).isZero();
    }

    @ParameterizedTest(name = "교체 여부 = {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("공용 FILE 등록·교체 준비 중 권한이 제거되면 기존 자료를 유지하고 준비 파일을 회수한다")
    void removalDuringCommonFilePreparationRevokesWritePermission(boolean replaceExistingFile) throws Exception {
        // given
        var original = upload(f.member, null, text("original.txt", "원본"));
        String originalKey = deliverableRepository.findById(original.id()).orElseThrow().getFileKey();
        Long spaceId = teamRepository.findById(f.team).orElseThrow().getSpaceId();
        var prepared = new CountDownLatch(1);
        var continueWrite = new CountDownLatch(1);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            prepared.countDown();
            if (!continueWrite.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("파일 처리 대기 시간 초과");
            return null;
        }).when(localFileStore).write(anyString(), any(byte[].class));
        var executor = Executors.newSingleThreadExecutor();
        try {
            // when
            var writing = executor.submit(() -> outcome(() -> {
                var file = text("new.txt", "새 파일");
                if (replaceExistingFile) {
                    deliverableCommandService.update(f.other, original.id(), patchDto("{\"expectedVersion\":0}"), file);
                } else {
                    upload(f.other, null, file);
                }
            }));
            assertThat(prepared.await(10, TimeUnit.SECONDS)).isTrue();
            spaceMembershipRemovalService.removeMember(f.manager, spaceId, f.other);
            continueWrite.countDown();
            // then
            assertThat(writing.get(10, TimeUnit.SECONDS)).isEqualTo("FORBIDDEN");
            assertThat(deliverableQueryService.getDeliverables(f.member, f.team, null, 0, 20, DEFAULT_SEARCH)).containsExactly(original);
            assertThat(localFileStore.exists(originalKey)).isTrue();
            assertThat(jobCount()).isEqualTo(1);
            String preparedKey = jdbcTemplate.queryForObject("SELECT file_key FROM file_cleanup_jobs", String.class);
            fileCleanupService.processDueFileCleanupJobs();
            assertThat(jobCount()).isZero();
            assertThat(localFileStore.exists(preparedKey)).isFalse();
            try (var stream = deliverableQueryService.downloadDeliverableFile(f.member, original.id(), null).stream()) {
                assertThat(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("원본");
            }
        } finally {
            continueWrite.countDown();
            executor.shutdownNow();
        }
    }

    @Test @DisplayName("PATCH 생략·null·빈 수정·유형/연결 변경을 계약에 맞게 검증한다")
    void patchPresenceRules() throws Exception {
        var d = create(f.member, null, "제목", "내용");
        for (String body : List.of("{\"expectedVersion\":0}", "{\"expectedVersion\":-1,\"title\":\"변경\"}",
                "{\"title\":\"변경\"}", "{\"expectedVersion\":0,\"title\":null}",
                "{\"expectedVersion\":0,\"text\":null}",
                "{\"expectedVersion\":0,\"type\":\"TEXT\"}", "{\"expectedVersion\":0,\"taskId\":null}",
                "{\"expectedVersion\":0,\"file\":\"invalid\"}")) {
            mockMvc.perform(patch("/api/deliverables/"+d.id()).with(as(f.member)).with(csrf().asHeader())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        var changed = deliverableCommandService.update(f.member, d.id(), patchDto("{\"expectedVersion\":0,\"description\":null}"), null);
        assertThat(changed.description()).isNull(); assertThat(changed.text()).isEqualTo("내용");
        deliverableCommandService.delete(f.member, d.id(), 1L);
    }

    @Test @DisplayName("동일 값 수정도 버전은 증가하지만 작업 활동 시각은 보존한다")
    void sameValuesDoNotRefreshActivity() {
        var task = task(f.member); var d = create(f.member, task.id(), "제목", "내용");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        var changed = deliverableCommandService.update(f.member, d.id(), patchDto("{\"expectedVersion\":0,\"title\":\"제목\"}"), null);
        assertThat(changed.version()).isEqualTo(1); assertThat(changed.updatedAt().toInstant(ZoneOffset.ofHours(9))).isEqualTo(NOW.plusSeconds(60));
        var t = taskQueryService.getTask(f.member, task.id()).task();
        assertThat(t.version()).isEqualTo(2); assertThat(t.updatedAt().toInstant(ZoneOffset.ofHours(9))).isEqualTo(NOW.plusSeconds(60));
        assertThat(t.lastActivityAt().toInstant(ZoneOffset.ofHours(9))).isEqualTo(NOW);
        code(() -> deliverableCommandService.delete(f.member, d.id(), 0L), "VERSION_CONFLICT");
    }

    @Test @DisplayName("완료 상태의 등록·수정·삭제 및 타 팀 연결을 차단한다")
    void locksStatesAndTeamBoundaries() {
        var task = task(f.member); var d = create(f.member, task.id(), "자료", "내용");
        for (String state : List.of("DONE")) {
            jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ?='DONE' THEN updated_at ELSE NULL END WHERE id=?", state, state, task.id());
            code(() -> create(f.member, task.id(), "추가", "내용"), "TASK_LOCKED");
            code(() -> deliverableCommandService.update(f.member, d.id(), patchDto("{\"expectedVersion\":0,\"title\":\"변경\"}"), null), "TASK_LOCKED");
            code(() -> deliverableCommandService.delete(f.member, d.id(), 0L), "TASK_LOCKED");
        }
        code(() -> deliverableCommandService.createTextDeliverable(f.outsider, f.another, new CreateDeliverableRequest(task.id(), "자료", null, "내용")), "TASK_TEAM_MISMATCH");
        code(() -> deliverableQueryService.getDeliverables(f.outsider, f.another, task.id(), 0, 20, DEFAULT_SEARCH), "TASK_TEAM_MISMATCH");
    }

    @Test @DisplayName("목록은 생성 시각·ID 역순이며 페이지 경계와 작업 필터를 검사한다")
    void paginationAndFilters() throws Exception {
        var task = task(f.member); var linked = create(f.member, task.id(), "연결", "내용");
        for (int i=0;i<21;i++) create(f.member, null, "자료"+i, "내용");
        var first = deliverableQueryService.getDeliverables(f.member, f.team, null, 0, 20, DEFAULT_SEARCH);
        assertThat(first).hasSize(20); assertThat(first.get(0).id()).isGreaterThan(first.get(1).id());
        assertThat(deliverableQueryService.getDeliverables(f.member, f.team, null, 1, 20, DEFAULT_SEARCH)).hasSize(2);
        assertThat(deliverableQueryService.getDeliverables(f.member, f.team, task.id(), 0, 100, DEFAULT_SEARCH)).extracting(DeliverableResponse::id).containsExactly(linked.id());
        assertThat(deliverableQueryService.getDeliverables(f.member, f.team, null, 100, 20, DEFAULT_SEARCH)).isEmpty();
        for (String query : List.of("size=0", "size=101", "page=-1", "taskId=0")) {
            mockMvc.perform(get("/api/teams/"+f.team+"/deliverables?"+query).with(as(f.member))).andExpect(status().isBadRequest());
        }
    }

    @Test @DisplayName("평문 파일 업로드·인증 다운로드는 원본만 반환하고 저장 키를 노출하지 않는다")
    void uploadAndDownload() throws Exception {
        var uploadResponse = mockMvc.perform(multipart("/api/teams/"+f.team+"/deliverables/files").file(text("문서.md", "# 기획"))
                .file(new MockMultipartFile("metadata", "", "application/json", jsonMapper.writeValueAsBytes(new UploadDeliverableRequest(null, "기획", null)))).with(as(f.member)).with(csrf().asHeader()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.type").value("FILE"))
                .andExpect(jsonPath("$.file.contentType").value("text/markdown")).andReturn();
        var uploadBody = jsonMapper.readTree(uploadResponse.getResponse().getContentAsString());
        assertThat(uploadBody.properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                "id", "teamId", "taskId", "authorId", "title", "description", "type", "text",
                "version", "createdAt", "updatedAt", "file");
        assertThat(uploadBody.get("file").properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                "originalFilename", "contentType", "sizeBytes", "downloadPath");
        Long id = jdbcTemplate.queryForObject("SELECT id FROM deliverables", Long.class);
        mockMvc.perform(get("/api/deliverables/"+id+"/file").with(as(f.manager))).andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")))
                .andExpect(content().bytes("# 기획".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        mockMvc.perform(get("/api/deliverables/"+id+"/file").with(as(f.outsider))).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/deliverables/"+id+"/file")).andExpect(status().isUnauthorized());
        deliverableCommandService.delete(f.member, id, 0L);
        mockMvc.perform(get("/api/deliverables/"+id+"/file").with(as(f.member))).andExpect(status().isNotFound());
        fileCleanupService.processDueFileCleanupJobs(); assertThat(jobCount()).isZero();
    }

    @Test @DisplayName("FILE 교체는 JSON metadata와 file 파트를 요구하며 JSON만으로 메타데이터도 수정한다")
    void multipartReplacementContract() throws Exception {
        var d = upload(f.member, null, text("result.txt", "원본"));
        var metadata = new MockMultipartFile("metadata", "", "application/json", "{\"expectedVersion\":0,\"description\":null}".getBytes());
        mockMvc.perform(multipart(org.springframework.http.HttpMethod.PATCH, "/api/deliverables/"+d.id()).file(metadata).file(text("new.txt", "교체"))
                .with(as(f.member)).with(csrf().asHeader())).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.file.originalFilename").value("new.txt")).andExpect(jsonPath("$.description").isEmpty());
        mockMvc.perform(patch("/api/deliverables/"+d.id()).with(as(f.member)).with(csrf().asHeader()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":1,\"title\":\"파일 제목\"}")).andExpect(status().isOk());
        mockMvc.perform(multipart(org.springframework.http.HttpMethod.PATCH, "/api/deliverables/"+d.id()).file(text("new.txt", "파일"))
                .param("expectedVersion", "2").with(as(f.member)).with(csrf().asHeader())).andExpect(status().isBadRequest());
        mockMvc.perform(multipart(org.springframework.http.HttpMethod.PATCH, "/api/deliverables/"+d.id()).file(metadata).with(as(f.member)).with(csrf().asHeader()))
                .andExpect(status().isBadRequest());
        var nonFile = create(f.member, null, "텍스트", "내용");
        mockMvc.perform(multipart(org.springframework.http.HttpMethod.PATCH, "/api/deliverables/"+nonFile.id()).file(metadata).file(text("x.txt", "파일"))
                .with(as(f.member)).with(csrf().asHeader())).andExpect(status().isBadRequest());
    }

    @ParameterizedTest @ValueSource(strings = {"같은 내용", "다른 내용"})
    @DisplayName("파일 교체는 이름·크기가 같아도 활동으로 기록하고 최신 원본을 유지한다")
    void fileReplacementRefreshesActivity(String replacementText) {
        var task = task(f.member); var d = upload(f.member, task.id(), text("same.txt", "같은 내용"));
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        deliverableCommandService.update(f.member, d.id(), patchDto("{\"expectedVersion\":0}"), text("same.txt", replacementText));
        assertThat(taskQueryService.getTask(f.member, task.id()).task().lastActivityAt().toInstant(ZoneOffset.ofHours(9))).isEqualTo(NOW.plusSeconds(60));
        assertThat(jobCount()).isEqualTo(1); fileCleanupService.processDueFileCleanupJobs(); assertThat(jobCount()).isZero();
        try (var stream = deliverableQueryService.downloadDeliverableFile(f.member, d.id(), null).stream()) { assertThat(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(replacementText); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    @Test @DisplayName("파일당 정확히10 MiB는 허용하고 초과·누락·빈 파일은 통일 오류로 거절한다")
    void fileSizeBoundaries() {
        byte[] bytes = new byte[10485760]; java.util.Arrays.fill(bytes, (byte)'a');
        var d = upload(f.member, null, new MockMultipartFile("file", "large.txt", "text/plain", bytes));
        assertThat(d.file().sizeBytes()).isEqualTo(10485760);
        code(() -> filePreparationService.prepare(new MockMultipartFile("file", "large.txt", "text/plain", new byte[10485761])), "FILE_TOO_LARGE");
        code(() -> filePreparationService.prepare(null), "INVALID_REQUEST");
        code(() -> filePreparationService.prepare(text("empty.txt", "")), "INVALID_REQUEST");
    }

    @Test @DisplayName("원본 파일 시그니처·UTF-8·파일명을 검사하며 신규 이미지 업로드를 제한한다")
    void validatesFileFormats() throws Exception {
        assertThat(upload(f.member, null, text("valid.txt", "내용")).file().contentType()).isEqualTo("text/plain");
        for (String ext : List.of("png", "jpeg")) {
            var out = new ByteArrayOutputStream(); ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), ext, out);
            code(() -> filePreparationService.prepare(new MockMultipartFile("file", "image."+ext, "application/octet-stream", out.toByteArray())),
                    "INVALID_DELIVERABLE_FILE");
        }
        try (var pdf = getClass().getResourceAsStream("/deliverables/minimal.pdf")) {
            assertThat(pdf).isNotNull();
            assertThat(upload(f.member, null, new MockMultipartFile("file", "report.pdf", "text/plain", pdf.readAllBytes())).file().contentType()).isEqualTo("application/pdf");
        }
        for (String name : List.of("fake.pdf", "fake.png", "x.exe", "../evil.txt", "..\\evil.txt", "bad\n.txt")) {
            code(() -> filePreparationService.prepare(text(name, "wrong format")), "INVALID_DELIVERABLE_FILE");
        }
        code(() -> filePreparationService.prepare(new MockMultipartFile("file", "invalid.txt", "text/plain", new byte[]{(byte)255})), "INVALID_DELIVERABLE_FILE");
    }

    @Test @DisplayName("파일 교체 DB 실패는 기존 원본·참조를 보존하고 준비 파일만 회수한다")
    void replacementRollback() throws Exception {
        var d = upload(f.member, null, text("old.txt", "원본"));
        jdbcTemplate.execute("CREATE FUNCTION fail_deliverable_update() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test failure'; END $$");
        jdbcTemplate.execute("CREATE TRIGGER fail_deliverable BEFORE UPDATE ON deliverables FOR EACH ROW EXECUTE FUNCTION fail_deliverable_update()");
        try {
            assertThatThrownBy(() -> deliverableCommandService.update(f.member, d.id(), patchDto("{\"expectedVersion\":0}"), text("new.txt", "새 내용"))).isInstanceOf(RuntimeException.class);
            assertThat(deliverableQueryService.getDeliverables(f.member, f.team, null, 0, 20, DEFAULT_SEARCH).get(0)).isEqualTo(d);
            try (var stream = deliverableQueryService.downloadDeliverableFile(f.member, d.id(), null).stream()) { assertThat(stream.readAllBytes()).isEqualTo("원본".getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
            assertThat(jobCount()).isEqualTo(1); fileCleanupService.processDueFileCleanupJobs(); assertThat(jobCount()).isZero();
        } finally { jdbcTemplate.execute("DROP TRIGGER fail_deliverable ON deliverables"); jdbcTemplate.execute("DROP FUNCTION fail_deliverable_update()"); }
    }

    @Test @DisplayName("삭제 파일 정리 실패는 DB 큐에 남고 새 worker 호출에서 재시도 후 제거된다")
    void persistentCleanupRetry() {
        var d = upload(f.member, null, text("delete.txt", "내용"));
        String key = jdbcTemplate.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, d.id());
        deliverableCommandService.delete(f.member, d.id(), 0L);
        doThrow(new IllegalStateException("disk busy")).when(localFileStore).delete(key);
        fileCleanupService.processDueFileCleanupJobs(); assertThat(jobCount()).isEqualTo(1); assertThat(localFileStore.exists(key)).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT attempts FROM file_cleanup_jobs", Integer.class)).isEqualTo(1);
        doCallRealMethod().when(localFileStore).delete(key); when(clock.instant()).thenReturn(NOW.plusSeconds(61));
        fileCleanupService.processDueFileCleanupJobs(); assertThat(jobCount()).isZero(); assertThat(localFileStore.exists(key)).isFalse();
        code(() -> deliverableQueryService.downloadDeliverableFile(f.member, d.id(), null), "DELIVERABLE_NOT_FOUND");
    }

    @Test
    @DisplayName("파일 확정 중인 정리 작업은 건너뛰고 확정이 롤백되면 다음 정리에서 회수한다")
    void skipsClaimedCleanupJobUntilClaimRollsBack() {
        // given
        var claimedFile = filePreparationService.prepare(text("claimed.txt", "확정 중인 파일"));
        var otherPreparedFile = filePreparationService.prepare(text("abandoned.txt", "미확정 파일"));
        when(clock.instant()).thenReturn(NOW.plusSeconds(3601));
        var executor = Executors.newSingleThreadExecutor();

        // when
        try {
            new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                fileCleanupService.claimPreparedFile(claimedFile.fileKey());
                var cleanupFuture = executor.submit(fileCleanupService::processDueFileCleanupJobs);
                assertThatCode(() -> cleanupFuture.get(10, TimeUnit.SECONDS)).doesNotThrowAnyException();
                assertThat(localFileStore.exists(claimedFile.fileKey())).isTrue();
                assertThat(localFileStore.exists(otherPreparedFile.fileKey())).isFalse();
                transaction.setRollbackOnly();
            });
        } finally {
            executor.shutdownNow();
        }

        // then
        assertThat(jobCount()).isEqualTo(1);
        assertThat(localFileStore.exists(claimedFile.fileKey())).isTrue();
        fileCleanupService.processDueFileCleanupJobs();
        assertThat(jobCount()).isZero();
        assertThat(localFileStore.exists(claimedFile.fileKey())).isFalse();
    }

    @Test @DisplayName("원본 등록 전 재시작에 남은 준비 파일을 영속 예약 만료 후 회수한다")
    void recoversAbandonedPreparation() {
        var prepared = filePreparationService.prepare(text("abandoned.txt", "미확정"));
        assertThat(jobCount()).isEqualTo(1); fileCleanupService.processDueFileCleanupJobs(); assertThat(localFileStore.exists(prepared.fileKey())).isTrue();
        when(clock.instant()).thenReturn(NOW.plusSeconds(3601)); fileCleanupService.processDueFileCleanupJobs();
        assertThat(jobCount()).isZero(); assertThat(localFileStore.exists(prepared.fileKey())).isFalse();
        fileCleanupService.reservePreparedFileCleanup("originals/"+UUID.randomUUID()); when(clock.instant()).thenReturn(NOW.plusSeconds(7202));
        fileCleanupService.processDueFileCleanupJobs(); assertThat(jobCount()).isZero();
    }

    @Test @DisplayName("작업 삭제는 연결 산출물·파일 정리 작업과 원자적으로 처리하고 미연결 자료를 유지한다")
    void taskDeletionCleansLinkedOnly() {
        var task = task(f.member); var d = upload(f.member, task.id(), text("linked.txt", "내용"));
        create(f.member, task.id(), "텍스트", "내용"); var unlinked = upload(f.member, null, text("team.txt", "자료"));
        taskCommandService.deleteTask(f.leader, task.id(), 2L);
        assertThat(deliverableRepository.existsById(d.id())).isFalse(); assertThat(deliverableRepository.existsById(unlinked.id())).isTrue();
        assertThat(jobCount()).isEqualTo(1); fileCleanupService.processDueFileCleanupJobs(); assertThat(jobCount()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE action LIKE '%DELIVERABLE%DELET%'", Integer.class)).isZero();
    }

    @Test @DisplayName("원본 파일이 누락되거나 TEXT 다운로드이면 각각 명시한404·400을 반환한다")
    void downloadErrors() {
        var d = upload(f.member, null, text("missing.txt", "내용"));
        String key = jdbcTemplate.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, d.id()); localFileStore.delete(key);
        code(() -> deliverableQueryService.downloadDeliverableFile(f.member, d.id(), null), "DELIVERABLE_FILE_NOT_FOUND");
        var text = create(f.member, null, "텍스트", "내용"); code(() -> deliverableQueryService.downloadDeliverableFile(f.member, text.id(), null), "INVALID_DELIVERABLE_TYPE");
    }

    @Test @DisplayName("동시 수정·삭제는 같은 산출물 버전으로 하나만 성공한다")
    void concurrentVersionCheck() throws Exception {
        var d = create(f.member, null, "제목", "내용");
        var results = concurrently(() -> outcome(() -> deliverableCommandService.update(f.member, d.id(), patchDto("{\"expectedVersion\":0,\"title\":\"변경\"}"), null)),
                () -> outcome(() -> deliverableCommandService.delete(f.member, d.id(), 0L)));
        assertThat(results).contains("OK");
        assertThat(results.stream().filter("OK"::equals)).hasSize(1);
        assertThat(results).anyMatch(s -> s.equals("VERSION_CONFLICT") || s.equals("DELIVERABLE_NOT_FOUND"));
    }

    @Test @DisplayName("팀 잔여6 MiB에서 두4 MiB 업로드는 하나만 허용하여1 GiB 한도를 지킨다")
    void concurrentQuota() throws Exception {
        var d = upload(f.member, null, text("quota.txt", "내용"));
        // 원본 메타데이터로 용량 경계를 구성하고 실제 파일은 작게 유지한다.
        jdbcTemplate.update("""
                INSERT INTO deliverables(team_id,author_id,title,type,file_key,original_filename,content_type,
                  size_bytes,version,created_at,updated_at)
                SELECT ?,?,'용량 경계','FILE','originals/'||gen_random_uuid(),'seed.txt','text/plain',
                  LEAST(10485760, ? - (n-1)*10485760::bigint),0,now(),now()
                FROM generate_series(1,102) n
                """, f.team, f.member, 1073741824L-6*1048576L-d.file().sizeBytes());
        byte[] bytes = new byte[4*1048576]; java.util.Arrays.fill(bytes, (byte)'a');
        var result = concurrently(() -> outcome(() -> upload(f.member, null, new MockMultipartFile("file", "a.txt", "text/plain", bytes))),
                () -> outcome(() -> upload(f.other, null, new MockMultipartFile("file", "b.txt", "text/plain", bytes))));
        assertThat(result).containsExactlyInAnyOrder("OK", "TEAM_STORAGE_LIMIT_EXCEEDED");
        assertThat(deliverableRepository.sumOriginalFileBytesByTeamId(f.team)).isLessThanOrEqualTo(1073741824L);
    }

    @Test @DisplayName("미연결 TEXT 수정은 팀 용량 잠금을 기다리지 않는다")
    void textWritesDoNotTakeTeamLock() throws Exception {
        var d = create(f.member, null, "제목", "내용"); var pool = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(platformTransactionManager).executeWithoutResult(tx -> {
                teamRepository.findByIdForUpdate(f.team).orElseThrow();
                var result = pool.submit(() -> deliverableCommandService.update(f.member, d.id(), patchDto("{\"expectedVersion\":0,\"title\":\"독립 수정\"}"), null));
                try { assertThat(result.get(5, TimeUnit.SECONDS).version()).isEqualTo(1); }
                catch (Exception e) { throw new IllegalStateException(e); }
            });
        } finally { pool.shutdownNow(); }
    }

    @Test @DisplayName("TEXT 입력 경계와 FILE 잘못된 등록·CSRF를 검사한다")
    void requestValidationAndCsrf() throws Exception {
        for (String content : List.of("", " ", "x".repeat(20001))) code(() -> create(f.member, null, "제목", content), "INVALID_REQUEST");
        var d = create(f.member, null, "제목", "내용");
        mockMvc.perform(delete("/api/deliverables/"+d.id()).param("expectedVersion", "0").with(as(f.member)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        mockMvc.perform(multipart("/api/teams/"+f.team+"/deliverables/files").file(new MockMultipartFile("metadata", "", "application/json", jsonMapper.writeValueAsBytes(new UploadDeliverableRequest(null, "파일", null)))).with(as(f.member)).with(csrf().asHeader()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test @DisplayName("작업 삭제 트랜잭션 롤백은 연결 자료·정리 큐·파일을 함께 보존한다")
    void taskDeletionRollbackIsAtomic() {
        var task = task(f.member); var d = upload(f.member, task.id(), text("linked.txt", "내용"));
        String key = jdbcTemplate.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, d.id());
        new TransactionTemplate(platformTransactionManager).executeWithoutResult(tx -> {
            taskCommandService.deleteTask(f.leader, task.id(), 1L); tx.setRollbackOnly();
        });
        assertThat(deliverableRepository.existsById(d.id())).isTrue(); assertThat(taskRepository.existsById(task.id())).isTrue();
        assertThat(jobCount()).isZero(); fileCleanupService.processDueFileCleanupJobs(); assertThat(localFileStore.exists(key)).isTrue();
    }

    @Test @DisplayName("신규 FILE DB 등록 실패는 참조를 남기지 않고 준비 파일만 회수한다")
    void failedRegistrationIsRecoverable() {
        jdbcTemplate.execute("CREATE FUNCTION fail_deliverable_insert() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test failure'; END $$");
        jdbcTemplate.execute("CREATE TRIGGER fail_deliverable_insert BEFORE INSERT ON deliverables FOR EACH ROW EXECUTE FUNCTION fail_deliverable_insert()");
        try {
            assertThatThrownBy(() -> upload(f.member, null, text("new.txt", "내용"))).isInstanceOf(RuntimeException.class);
            assertThat(deliverableRepository.count()).isZero(); assertThat(jobCount()).isEqualTo(1);
            fileCleanupService.processDueFileCleanupJobs(); assertThat(jobCount()).isZero();
        } finally { jdbcTemplate.execute("DROP TRIGGER fail_deliverable_insert ON deliverables"); jdbcTemplate.execute("DROP FUNCTION fail_deliverable_insert()"); }
    }

    @Test @DisplayName("파일 준비 저장 실패도 영속 예약을 통해 회수한다")
    void failedFileWriteKeepsCleanupJob() {
        doThrow(new IllegalStateException("disk full")).when(localFileStore).write(anyString(), any(byte[].class));
        assertThatThrownBy(() -> upload(f.member, null, text("new.txt", "내용"))).isInstanceOf(IllegalStateException.class);
        assertThat(deliverableRepository.count()).isZero(); assertThat(jobCount()).isEqualTo(1);
        fileCleanupService.processDueFileCleanupJobs(); assertThat(jobCount()).isZero();
    }

    private UUID user(String name) { return authService.login(new GoogleIdentity(name, name+"@example.com", name)).id(); }

    @Test @DisplayName("산출물 전체에서 제목·원본 파일명을 문자 그대로 검색한 뒤 페이지를 나눈다")
    void searchesAllPagesAndEscapesLikeCharacters() throws Exception {
        var target = create(f.member, null, "API 예외 기획안", "내용");
        var file = upload(f.member, null, text("Release_100%.md", "# 결과"));
        for (int index = 0; index < 22; index++) create(f.other, null, "추가 자료 " + index, "내용");
        deliverableCommandService.createTextDeliverable(f.outsider, f.another, new CreateDeliverableRequest(null, "API 다른 팀", null, "내용"));
        assertThat(deliverableQueryService.getDeliverables(f.member, f.team, null, 0, 20, DEFAULT_SEARCH)).extracting(DeliverableResponse::id).doesNotContain(target.id());
        mockMvc.perform(get("/api/teams/" + f.team + "/deliverables").with(as(f.member)).param("q", " api ").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(target.id()));
        for (String literal : List.of("100%", "_")) {
            mockMvc.perform(get("/api/teams/" + f.team + "/deliverables").with(as(f.manager)).param("q", literal))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].id").value(file.id()));
        }
        mockMvc.perform(get("/api/teams/" + f.team + "/deliverables").with(as(f.member)).param("q", "%' OR 1=1 --"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @Test @DisplayName("유형·등록자·공용 또는 작업 범위를 함께 적용하고 읽기 권한을 유지한다")
    void combinesSearchFiltersWithinTeamPermissions() throws Exception {
        var common = create(f.member, null, "공용 자료", "내용");
        var linkedTask = task(f.member);
        var linked = create(f.member, linkedTask.id(), "작업 자료", "내용");
        create(f.other, null, "다른 등록자", "내용");
        upload(f.member, null, text("result.md", "# 결과"));
        String path = "/api/teams/" + f.team + "/deliverables";
        mockMvc.perform(get(path).with(as(f.manager)).param("type", "TEXT")
                        .param("authorId", f.member.toString()).param("unlinkedOnly", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(common.id()));
        mockMvc.perform(get(path).with(as(f.member)).param("taskId", linkedTask.id().toString()).param("type", "TEXT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(linked.id()));
        mockMvc.perform(get(path).with(as(f.member)).param("type", "FILE").param("authorId", f.other.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        for (UUID user : List.of(f.pending, f.outsider)) {
            mockMvc.perform(get(path).with(as(user)).param("q", "자료").param("unlinkedOnly", "true"))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(get(path).with(as(f.member)).param("taskId", linkedTask.id().toString()).param("unlinkedOnly", "true"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test @DisplayName("기본·이름·수정일 정렬과 페이지 경계 및 잘못된 탐색 조건을 검증한다")
    void sortsBeforePaginationAndValidatesSearchParameters() throws Exception {
        var first = create(f.member, null, "Alpha", "내용");
        var second = create(f.member, null, "Beta", "내용");
        var third = create(f.member, null, "Beta", "내용");
        String path = "/api/teams/" + f.team + "/deliverables";
        mockMvc.perform(get(path).with(as(f.member)).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(third.id()));
        mockMvc.perform(get(path).with(as(f.member)).param("sort", "TITLE_ASC").param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(third.id()));
        mockMvc.perform(get(path).with(as(f.member)).param("sort", "TITLE_ASC").param("page", "2").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(second.id()));
        jdbcTemplate.update("UPDATE deliverables SET updated_at=updated_at+interval '1 hour' WHERE id=?", first.id());
        mockMvc.perform(get(path).with(as(f.member)).param("sort", "UPDATED_DESC").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(first.id()));
        mockMvc.perform(get(path).with(as(f.member)).param("page", "3").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        for (var invalid : java.util.Map.of("q", "x".repeat(101), "sort", "UNKNOWN", "type", "URL",
                "authorId", "invalid", "unlinkedOnly", "maybe").entrySet()) {
            mockMvc.perform(get(path).with(as(f.member)).param(invalid.getKey(), invalid.getValue()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }
    private LocalDateTime at(String value) { return LocalDateTime.parse(value); }
    private TaskResponse task(UUID... users) {
        return taskCommandService.createTask(f.leader, f.team, new CreateTaskRequest("작업", "설명", 90, (at("2026-10-10T09:00:00")).minusDays(1), at("2026-10-10T09:00:00"),
                java.util.stream.IntStream.range(0, users.length).mapToObj(i -> new TaskAssigneeRequest(users[i], 100/users.length)).toList()));
    }
    private DeliverableResponse create(UUID user, Long taskId, String title, String content) { return deliverableCommandService.createTextDeliverable(user, f.team,
            new CreateDeliverableRequest(taskId, title, "설명", content)); }
    private DeliverableResponse upload(UUID user, Long taskId, MockMultipartFile file) { return deliverableCommandService.createFileDeliverable(user, f.team,
            new UploadDeliverableRequest(taskId, "파일", "설명"), file); }
    private MockMultipartFile text(String filename, String content) { return new MockMultipartFile("file", filename, "application/octet-stream", content.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
    private UpdateDeliverableRequest patchDto(String json) { try { return jsonMapper.readValue(json, UpdateDeliverableRequest.class); } catch (Exception e) { throw new IllegalStateException(e); } }
    private RequestPostProcessor as(UUID user) { return authentication(UsernamePasswordAuthenticationToken.authenticated(user.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER")))); }
    private long jobCount() { return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM file_cleanup_jobs", Long.class); }
    private void code(Runnable action, String code) { assertThatThrownBy(action::run).isInstanceOf(ApiException.class).extracting("code").isEqualTo(code); }
    private String outcome(Runnable action) { try { action.run(); return "OK"; } catch (ApiException e) { return e.getCode(); } }
    private List<String> concurrently(java.util.concurrent.Callable<String> a, java.util.concurrent.Callable<String> b) throws Exception {
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        try { var first = pool.submit(() -> { start.await(); return a.call(); }); var second = pool.submit(() -> { start.await(); return b.call(); }); start.countDown();
            return List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        } finally { pool.shutdownNow(); }
    }
    private static Path temporaryDirectory() { try { return Files.createTempDirectory("fairplay-deliverable-test-"); } catch (Exception e) { throw new IllegalStateException(e); } }
    @AfterAll static void removeFiles() throws Exception { try(var paths=Files.walk(ROOT)) { for(Path p:paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); } }
    private record Fixture(Long team, Long another, UUID manager, UUID leader, UUID member, UUID other, UUID pending, UUID outsider) {}
}
