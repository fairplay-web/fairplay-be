package com.fairplay.dashboard;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class MemberContributionIntegrationTest extends PostgresIntegrationTest {
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-10-20T21:00:00");
    private static final String MY_DESCRIPTION = "제가 자료를 분석하고 주요 결과를 정리했습니다.";
    private static final String OTHER_DESCRIPTION = "다른 담당자가 직접 작성한 수행 설명입니다.";
    private static final String ORIGINAL_TEXT = "산출물 원본에만 들어 있는 내용입니다.";
    private static final Path STORAGE = temporaryDirectory();

    @DynamicPropertySource static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.deliverables.storage-root", () -> STORAGE.toString());
    }

    @TestConfiguration
    static class TimeConfiguration {
        @Bean @Primary Clock contributionClock() { return Clock.fixed(NOW.toInstant(ZoneOffset.ofHours(9)), ZoneOffset.ofHours(9)); }
    }

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired PlatformTransactionManager platformTransactionManager;

    private record Fixture(UUID manager, UUID leader, UUID member, UUID colleague, Long spaceId, Long teamId) { }

    @AfterAll static void removeTemporaryFiles() throws IOException {
        try (var paths = Files.walk(STORAGE)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    @Test @DisplayName("관리자는 현재 담당 작업의 네 상태와 대상자 배분·설명·산출물 요약만 조회한다")
    void returnsCurrentAssignedWorkAndLimitedDeliverableSummaries() throws Exception {
        // given
        Fixture fixture = fixture();
        long shared = createTask(fixture, Map.of(fixture.member(), 40, fixture.colleague(), 60));
        describe(fixture.member(), shared, MY_DESCRIPTION);
        describe(fixture.colleague(), shared, OTHER_DESCRIPTION);
        DeliverableResponse text = text(fixture, shared);
        DeliverableResponse file = deliverableCommandService.createFileDeliverable(fixture.member(), fixture.teamId(),
                new UploadDeliverableRequest(shared, "보고서 파일", null),
                new MockMultipartFile("file", "result.txt", "text/plain", ORIGINAL_TEXT.getBytes(StandardCharsets.UTF_8)));
        for (String taskStatus : List.of("IN_PROGRESS", "REVISING", "DONE")) {
            long taskId = createTask(fixture, Map.of(fixture.member(), 100));
            jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ?='DONE' THEN updated_at ELSE NULL END WHERE id=?", taskStatus, taskStatus, taskId);
        }
        createTask(fixture, Map.of(fixture.colleague(), 100));
        deliverableCommandService.createTextDeliverable(fixture.member(), fixture.teamId(),
                new CreateDeliverableRequest(null, "연결되지 않은 자료", null, ORIGINAL_TEXT));
        long version = taskQueryService.getTask(fixture.member(), shared).task().version();

        // when
        JsonNode result = response(fixture.manager(), fixture.teamId(), fixture.member());

        // then
        assertThat(result).hasSize(4);
        assertThat(result).extracting(row -> row.get("status").asText())
                .containsExactlyInAnyOrder("TODO", "IN_PROGRESS", "REVISING", "DONE");
        for (JsonNode row : result) assertFields(row, "taskId", "title", "status", "weight", "estimatedMinutes", "startAt", "dueAt", "allocationPercent",
                "contributionDescription", "contributionUpdatedAt", "taskVersion", "deliverableSummary");
        JsonNode sharedRow = task(result, shared);
        assertThat(sharedRow.get("title").asText()).isEqualTo("조사 결과 정리");
        assertThat(sharedRow.get("weight").asInt()).isEqualTo(3);
        assertThat(LocalDateTime.parse(sharedRow.get("dueAt").asText()).toInstant(ZoneOffset.ofHours(9))).isEqualTo(NOW.plusDays(2).toInstant(ZoneOffset.ofHours(9)));
        assertThat(sharedRow.get("allocationPercent").asInt()).isEqualTo(40);
        assertThat(sharedRow.get("contributionDescription").asText()).isEqualTo(MY_DESCRIPTION);
        assertThat(LocalDateTime.parse(sharedRow.get("contributionUpdatedAt").asText()).toInstant(ZoneOffset.ofHours(9))).isEqualTo(NOW.toInstant(ZoneOffset.ofHours(9)));
        assertThat(sharedRow.get("taskVersion").asLong()).isEqualTo(version);
        assertThat(sharedRow.get("deliverableSummary")).hasSize(2);
        assertThat(sharedRow.get("deliverableSummary")).extracting(row -> row.get("id").asLong()).containsExactly(text.id(), file.id());
        assertThat(sharedRow.get("deliverableSummary")).extracting(row -> row.get("type").asText()).containsExactly("TEXT", "FILE");
        for (JsonNode summary : sharedRow.get("deliverableSummary")) assertFields(summary, "id", "title", "type", "version");
        assertThat(sharedRow.get("deliverableSummary").get(0).get("title").asText()).isEqualTo(text.title());
        assertThat(sharedRow.get("deliverableSummary").get(1).get("version").asLong()).isEqualTo(file.version());
        for (JsonNode row : result) if (row.get("taskId").asLong() != shared) {
            assertThat(row.get("contributionDescription").isNull()).isTrue();
            assertThat(row.get("contributionUpdatedAt").isNull()).isTrue();
            assertThat(row.get("deliverableSummary")).isEmpty();
        }
        assertThat(result.toString()).doesNotContain(OTHER_DESCRIPTION, ORIGINAL_TEXT, "fileKey", "downloadPath", "originalFilename",
                "evaluatorId", "scores", "연결되지 않은 자료");
    }

    @Test @DisplayName("담당 변경·작업 삭제를 현재 목록에 반영하고 다른 팀의 같은 사용자 작업은 제외한다")
    void reflectsCurrentAssignmentsAndDeletionWithinSelectedTeam() throws Exception {
        // given
        Fixture fixture = fixture();
        long reassigned = createTask(fixture, Map.of(fixture.member(), 40, fixture.colleague(), 60));
        describe(fixture.member(), reassigned, MY_DESCRIPTION);
        Fixture other = fixture();
        spaceMembershipRepository.save(new SpaceMembership(other.spaceId(), fixture.member(), SpaceMemberRole.USER));
        teamMembershipRepository.save(new TeamMembership(other.teamId(), other.spaceId(), fixture.member(), TeamMembershipStatus.APPROVED));
        createTask(other, Map.of(fixture.member(), 100));
        assertThat(response(fixture.manager(), fixture.teamId(), fixture.member())).hasSize(1);

        // when
        taskCommandService.updateTask(fixture.member(), reassigned, new UpdateTaskRequest(taskQueryService.getTask(fixture.member(), reassigned).task().version(),
                null, null, null, null, null, null, List.of(new TaskAssigneeRequest(fixture.colleague(), 100)), null));

        // then
        assertThat(response(fixture.manager(), fixture.teamId(), fixture.member())).isEmpty();
        long deleted = createTask(fixture, Map.of(fixture.member(), 100));
        taskCommandService.deleteTask(fixture.leader(), deleted, taskQueryService.getTask(fixture.member(), deleted).task().version());
        assertThat(response(fixture.manager(), fixture.teamId(), fixture.member())).isEmpty();
        assertThat(response(fixture.manager(), fixture.teamId(), fixture.leader())).isEmpty();
    }

    @Test @DisplayName("현재 작업을 생성 시각 내림차순으로 정렬하고 같은 시각은 ID 내림차순으로 제공한다")
    void sortsByCreationTimeAndTaskIdDescending() throws Exception {
        // given
        Fixture fixture = fixture();
        long older = createTask(fixture, Map.of(fixture.member(), 100));
        long sameFirst = createTask(fixture, Map.of(fixture.member(), 100));
        long sameSecond = createTask(fixture, Map.of(fixture.member(), 100));
        long earlierWithHighestId = createTask(fixture, Map.of(fixture.member(), 100));
        jdbcTemplate.update("UPDATE tasks SET created_at=? WHERE id=?", NOW.minusHours(1), older);
        jdbcTemplate.update("UPDATE tasks SET created_at=? WHERE id=?", NOW.minusHours(2), earlierWithHighestId);

        // when / then
        assertThat(response(fixture.manager(), fixture.teamId(), fixture.member())).extracting(row -> row.get("taskId").asLong())
                .containsExactly(sameSecond, sameFirst, older, earlierWithHighestId);
    }

    @Test @DisplayName("세션·양수 팀 ID·UUID 형식과 관리자 권한·현재 승인 대상자 오류를 구분한다")
    void enforcesInputManagerScopeAndApprovedTarget() throws Exception {
        // given
        Fixture fixture = fixture(), other = fixture();
        UUID pending = addSpaceUser(fixture.spaceId(), "대기 사용자"), rejected = addSpaceUser(fixture.spaceId(), "거절 사용자");
        teamMembershipRepository.save(new TeamMembership(fixture.teamId(), fixture.spaceId(), pending, TeamMembershipStatus.PENDING));
        teamMembershipRepository.save(new TeamMembership(fixture.teamId(), fixture.spaceId(), rejected, TeamMembershipStatus.REJECTED));
        UUID spaceOnly = addSpaceUser(fixture.spaceId(), "미소속 사용자");

        // when / then
        mockMvc.perform(get(path(fixture.teamId(), fixture.member()))).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        for (String invalid : List.of("0", "-1", "invalid")) mockMvc.perform(get("/api/teams/" + invalid + "/members/" + fixture.member() + "/contributions")
                        .with(as(fixture.manager()))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(get("/api/teams/" + fixture.teamId() + "/members/not-a-uuid/contributions").with(as(fixture.manager())))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        for (UUID actor : List.of(fixture.leader(), fixture.member(), fixture.colleague(), pending, spaceOnly, other.manager())) {
            expectError(actor, fixture.teamId(), fixture.member(), 403, "FORBIDDEN");
            expectError(actor, fixture.teamId(), UUID.randomUUID(), 403, "FORBIDDEN");
        }
        expectError(fixture.manager(), Long.MAX_VALUE, fixture.member(), 404, "TEAM_NOT_FOUND");
        expectError(fixture.manager(), other.teamId(), other.member(), 403, "FORBIDDEN");
        for (UUID target : List.of(pending, rejected, spaceOnly, fixture.manager(), other.member(), UUID.randomUUID())) {
            expectError(fixture.manager(), fixture.teamId(), target, 404, "TEAM_MEMBER_NOT_FOUND");
        }
    }

    @Test @DisplayName("해당 스페이스 관리자는 작업 상세를 읽지만 수정·수행 설명 변경·완료 권한은 얻지 않는다")
    void preservesTeamOperationPermissionBoundary() throws Exception {
        // given
        Fixture fixture = fixture();
        long task = createTask(fixture, Map.of(fixture.member(), 100));
        response(fixture.manager(), fixture.teamId(), fixture.member());

        // when / then
        mockMvc.perform(get("/api/tasks/" + task).with(as(fixture.manager()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.task.id").value(task))
                .andExpect(jsonPath("$.task.completionBlockReason").value("NOT_ASSIGNEE"));
        String version = jsonMapper.writeValueAsString(Map.of("expectedVersion", 0, "title", "관리자 수정"));
        mockMvc.perform(patch("/api/tasks/" + task).with(as(fixture.manager())).with(csrf()).contentType("application/json").content(version))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/tasks/" + task + "/contribution").with(as(fixture.manager())).with(csrf()).contentType("application/json")
                        .content(jsonMapper.writeValueAsString(Map.of("expectedVersion", 0, "contributionDescription", "관리자가 대신 작성한 수행 설명입니다."))))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/tasks/" + task).with(as(fixture.manager())).with(csrf()).contentType("application/json")
                        .content("{\"expectedVersion\":0,\"status\":\"DONE\"}"))
                .andExpect(status().isForbidden());
    }

    @Test @DisplayName("삭제 동결·구성 고정·FINAL 마감 이후에도 조회하며 작업·배분·산출물·감사 기록을 바꾸지 않는다")
    void readsFrozenOrClosedWorkWithoutMutation() throws Exception {
        // given
        Fixture fixture = fixture();
        long task = createTask(fixture, Map.of(fixture.member(), 100));
        describe(fixture.member(), task, MY_DESCRIPTION);
        text(fixture, task);
        teamDeletionService.createDeletionRequest(fixture.leader(), fixture.teamId());
        jdbcTemplate.update("UPDATE spaces SET membership_locked_at=? WHERE id=?", NOW, fixture.spaceId());
        jdbcTemplate.update("INSERT INTO evaluation_rounds(space_id,type,status,opens_at,closes_at,version) VALUES(?,'FINAL','CLOSED',?,?,0)",
                fixture.spaceId(), NOW.minusDays(2), NOW.minusDays(1));
        var before = workData();

        // when
        JsonNode first = response(fixture.manager(), fixture.teamId(), fixture.member());
        JsonNode second = response(fixture.manager(), fixture.teamId(), fixture.member());

        // then
        assertThat(first).hasSize(1);
        assertThat(second).isEqualTo(first);
        assertThat(workData()).isEqualTo(before);
    }

    @Test @DisplayName("작업·배분·설명·산출물이 함께 변경돼도 동일 시점의 조합을 반환한다")
    void preservesOneReadSnapshotAcrossWorkAndDeliverables() throws Exception {
        // given
        Fixture fixture = fixture();
        long task = createTask(fixture, Map.of(fixture.member(), 40, fixture.colleague(), 60));
        long deliverable = text(fixture, task).id();
        setWorkState(fixture, task, deliverable, false);
        CyclicBarrier start = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);

        // when / then
        try {
            var writer = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int iteration = 0; iteration < 30; iteration++) setWorkState(fixture, task, deliverable, iteration % 2 == 0);
                return null;
            });
            var reader = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int iteration = 0; iteration < 30; iteration++) {
                    JsonNode row = response(fixture.manager(), fixture.teamId(), fixture.member()).get(0);
                    boolean changed = row.get("title").asText().equals("변경된 작업");
                    assertThat(row.get("status").asText()).isEqualTo(changed ? "IN_PROGRESS" : "TODO");
                    assertThat(row.get("weight").asInt()).isEqualTo(changed ? 5 : 3);
                    assertThat(row.get("allocationPercent").asInt()).isEqualTo(changed ? 60 : 40);
                    assertThat(row.get("contributionDescription").asText()).isEqualTo(changed ? "변경된 수행 설명을 기록합니다." : MY_DESCRIPTION);
                    assertThat(row.get("taskVersion").asLong()).isEqualTo(changed ? 20 : 10);
                    assertThat(row.get("deliverableSummary")).hasSize(1);
                    assertThat(row.get("deliverableSummary").get(0).get("title").asText()).isEqualTo(changed ? "변경된 산출물" : "기존 산출물");
                    assertThat(row.get("deliverableSummary").get(0).get("version").asLong()).isEqualTo(changed ? 2 : 1);
                }
                return null;
            });
            writer.get(20, TimeUnit.SECONDS);
            reader.get(20, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }

    private void setWorkState(Fixture fixture, long task, long deliverable, boolean changed) {
        new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
            jdbcTemplate.update("UPDATE tasks SET title=?,status=?,weight=?,version=? WHERE id=?",
                    changed ? "변경된 작업" : "기존 작업", changed ? "IN_PROGRESS" : "TODO", changed ? 5 : 3, changed ? 20 : 10, task);
            jdbcTemplate.update("UPDATE task_assignments SET allocation_percent=?,contribution_description=?,contribution_updated_at=? WHERE task_id=? AND user_id=?",
                    changed ? 60 : 40, changed ? "변경된 수행 설명을 기록합니다." : MY_DESCRIPTION, NOW, task, fixture.member());
            jdbcTemplate.update("UPDATE task_assignments SET allocation_percent=? WHERE task_id=? AND user_id=?", changed ? 40 : 60, task, fixture.colleague());
            jdbcTemplate.update("UPDATE deliverables SET title=?,version=? WHERE id=?", changed ? "변경된 산출물" : "기존 산출물", changed ? 2 : 1, deliverable);
        });
    }

    private Fixture fixture() {
        UUID manager = user("관리자");
        var space = spaceService.createSpace(manager, "프로젝트", null, NOW.minusDays(1), NOW.plusDays(10));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), NOW.minusDays(1), NOW.plusDays(1), space.getVersion());
        UUID leader = addSpaceUser(space.getId(), "리더"), member = addSpaceUser(space.getId(), "팀원"), colleague = addSpaceUser(space.getId(), "팀원");
        long team = teamService.createTeam(leader, space.getId(), "팀").id();
        for (UUID user : List.of(member, colleague)) teamMembershipRepository.save(new TeamMembership(team, space.getId(), user, TeamMembershipStatus.APPROVED));

        return new Fixture(manager, leader, member, colleague, space.getId(), team);
    }

    private long createTask(Fixture fixture, Map<UUID, Integer> allocation) {
        return taskCommandService.createTask(fixture.leader(), fixture.teamId(), new CreateTaskRequest("조사 결과 정리", "분석 방법과 결과를 기록합니다.", 90,
                (NOW.plusDays(2)).minusDays(1),
                NOW.plusDays(2), allocation.entrySet().stream().map(entry -> new TaskAssigneeRequest(entry.getKey(), entry.getValue())).toList())).id();
    }

    private void describe(UUID user, long taskId, String description) {
        var request = new UpdateTaskContributionRequest();
        request.setExpectedVersion(taskQueryService.getTask(user, taskId).task().version());
        request.setContributionDescription(description);
        taskCommandService.updateContribution(user, taskId, request);
    }

    private DeliverableResponse text(Fixture fixture, long taskId) {
        return deliverableCommandService.createTextDeliverable(fixture.member(), fixture.teamId(), new CreateDeliverableRequest(taskId, "보고서 본문", null, ORIGINAL_TEXT));
    }

    private List<List<Map<String, Object>>> workData() {
        List<List<Map<String, Object>>> data = new ArrayList<>();
        for (String table : List.of("tasks", "task_assignments", "deliverables", "evaluation_rounds", "activity_logs")) data.add(jdbcTemplate.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        return data;
    }

    private JsonNode response(UUID userId, long teamId, UUID targetId) throws Exception {
        return jsonMapper.readTree(mockMvc.perform(get(path(teamId, targetId)).with(as(userId))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
    private void expectError(UUID userId, long teamId, UUID targetId, int httpStatus, String code) throws Exception {
        mockMvc.perform(get(path(teamId, targetId)).with(as(userId))).andExpect(status().is(httpStatus)).andExpect(jsonPath("$.code").value(code));
    }
    private JsonNode task(JsonNode rows, long taskId) {
        for (JsonNode row : rows) if (row.get("taskId").asLong() == taskId) return row;
        throw new AssertionError("담당 작업이 없습니다.");
    }
    private void assertFields(JsonNode node, String... fields) {
        assertThat(node.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(fields);
    }
    private UUID addSpaceUser(Long spaceId, String name) {
        UUID user = user(name);
        spaceMembershipRepository.save(new SpaceMembership(spaceId, user, SpaceMemberRole.USER));
        return user;
    }
    private UUID user(String name) {
        String subject = "member-contribution-" + UUID.randomUUID();
        return authService.login(new GoogleIdentity(subject, subject + "@example.invalid", name)).id();
    }
    private RequestPostProcessor as(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
    private String path(long teamId, UUID userId) { return "/api/teams/" + teamId + "/members/" + userId + "/contributions"; }
    private static Path temporaryDirectory() {
        try { return Files.createTempDirectory("fairplay-member-contribution-"); }
        catch (IOException failure) { throw new IllegalStateException(failure); }
    }
}
