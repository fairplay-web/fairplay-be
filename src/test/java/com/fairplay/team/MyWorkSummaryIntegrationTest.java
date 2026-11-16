package com.fairplay.team;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map.Entry;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class MyWorkSummaryIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-14T05:30:00Z");
    private static final LocalDateTime AS_OF = LocalDateTime.ofInstant(NOW, ZoneOffset.ofHours(9));
    private static final List<String> FIELDS = List.of("teamId", "asOf", "teamTotalWeight", "teamDoneWeight",
            "myAssignedWeight", "myDoneWeight", "teamProgressRate", "myAssignedShare", "myCompletedContributionRate",
            "myTaskCompletionRate", "myOverdueTaskCount");

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary Clock testClock() { return Clock.fixed(NOW, ZoneOffset.ofHours(9)); }
    }

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TaskCommandService taskCommandService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired PlatformTransactionManager platformTransactionManager;

    private record Fixture(UUID manager, UUID leader, UUID member, UUID colleague, Long spaceId, Long teamId) {}

    @Test @DisplayName("팀 홈은 가중치·본인 배분으로 집계하고 세션 사용자만의 정확한 11필드를 반환한다")
    void returnsWeightedSummaryForCurrentUser() throws Exception {
        Fixture fixture = fixture();
        createTask(fixture, 8, "DONE", Map.of(fixture.member(), 50, fixture.colleague(), 50));
        createTask(fixture, 2, "DONE", Map.of(fixture.leader(), 100));
        createTask(fixture, 5, "REVISING", Map.of(fixture.member(), 40, fixture.colleague(), 60));
        createTask(fixture, 5, "TODO", Map.of(fixture.colleague(), 100));
        Fixture otherTeam = fixture();
        createTask(otherTeam, 8, "DONE", Map.of(otherTeam.member(), 100));

        JsonNode summary = summary(fixture.member(), fixture.teamId());

        assertThat(summary.properties()).extracting(Entry::getKey).containsExactlyInAnyOrderElementsOf(FIELDS);
        assertThat(summary.get("teamId").asLong()).isEqualTo(fixture.teamId());
        assertThat(summary.get("asOf").asText()).isEqualTo("2026-10-14T14:30:00");
        assertNumbers(summary, "20", "10", "6", "4", "50", "30", "20", "66.67");
        assertThat(summary.get("myOverdueTaskCount").asInt()).isZero();
        JsonNode leader = summary(fixture.leader(), fixture.teamId());
        assertNumbers(leader, "20", "10", "2", "2", "50", "10", "10", "100");
        JsonNode colleague = summary(fixture.colleague(), fixture.teamId());
        assertNumbers(colleague, "20", "10", "12", "4", "50", "60", "20", "33.33");
    }

    @Test @DisplayName("공동 배분의 소수 분량을 버리지 않고 최종 비율만 반올림한다")
    void preservesFractionalAllocation() throws Exception {
        Fixture fixture = fixture();
        createTask(fixture, 1, "DONE", Map.of(fixture.member(), 33, fixture.colleague(), 67));
        createTask(fixture, 2, "TODO", Map.of(fixture.member(), 33, fixture.colleague(), 67));

        assertNumbers(summary(fixture.member(), fixture.teamId()),
                "3", "1", "0.99", "0.33", "33.33", "33", "11", "33.33");
    }

    @Test @DisplayName("비율의 소수 셋째 자리 5는 HALF_UP으로 소수 둘째 자리까지 반올림한다")
    void roundsHalfUp() throws Exception {
        Fixture fixture = fixture();
        createTask(fixture, 1, "DONE", Map.of(fixture.member(), 100));
        for (int weight : List.of(8, 8, 8, 5, 2)) createTask(fixture, weight, "TODO", Map.of(fixture.member(), 100));

        assertNumbers(summary(fixture.member(), fixture.teamId()), "32", "1", "32", "1", "3.13", "100", "3.13", "3.13");
    }

    @Test @DisplayName("작업 없는 1인 팀도 팀빌딩 종료 뒤 조회하며 합계·건수0과 네 null 비율을 생략하지 않는다")
    void returnsEmptySummaryForSoloTeamOutsideBuildingPeriod() throws Exception {
        Fixture fixture = fixture();
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id<>?", fixture.teamId(), fixture.leader());
        jdbcTemplate.update("UPDATE spaces SET team_building_closes_at=? WHERE id=?", AS_OF.minusMinutes(1), fixture.spaceId());

        JsonNode summary = summary(fixture.leader(), fixture.teamId());

        assertThat(summary.properties()).extracting(Entry::getKey).containsExactlyInAnyOrderElementsOf(FIELDS);
        assertNumbers(summary, "0", "0", "0", "0", null, null, null, null);
        assertThat(summary.get("myOverdueTaskCount").asInt()).isZero();
    }

    @Test @DisplayName("팀 작업이 있어도 미담당자는 담당·완료 비중0과 본인 완료율 null을 받는다")
    void returnsUnassignedSummary() throws Exception {
        Fixture fixture = fixture();
        createTask(fixture, 8, "DONE", Map.of(fixture.member(), 100));

        JsonNode summary = summary(fixture.leader(), fixture.teamId());

        assertNumbers(summary, "8", "8", "0", "0", "100", "0", "0", null);
        assertThat(summary.get("myOverdueTaskCount").asInt()).isZero();
    }

    @Test @DisplayName("수행 지연은 기한 지난 TODO·IN_PROGRESS·REVISING을 세고 동일 시각·DONE을 제외한다")
    void appliesOverdueStateAndTimeBoundaries() throws Exception {
        Fixture fixture = fixture();
        LocalDateTime before = AS_OF.minusNanos(1000);
        createDueTask(fixture, "TODO", before, fixture.member());
        createDueTask(fixture, "TODO", AS_OF, fixture.member());
        createDueTask(fixture, "TODO", AS_OF.plusNanos(1000), fixture.member());
        createDueTask(fixture, "IN_PROGRESS", before, fixture.member());
        createDueTask(fixture, "REVISING", before, fixture.member());
        createDueTask(fixture, "DONE", before, fixture.member());
        createDueTask(fixture, "TODO", before, fixture.colleague());

        JsonNode summary = summary(fixture.member(), fixture.teamId());

        assertThat(summary.get("myOverdueTaskCount").asInt()).isEqualTo(3);
        assertNumbers(summary, "7", "1", "6", "1", "14.29", "85.71", "14.29", "16.67");
    }


    @Test @DisplayName("현재 가중치·배분 변경과 담당 제외·작업 추가·삭제를 즉시 집계한다")
    void reflectsCurrentTaskAndAssignmentChanges() throws Exception {
        Fixture fixture = fixture();
        long taskId = createTask(fixture, 5, "TODO", Map.of(fixture.member(), 100));
        assertNumbers(summary(fixture.member(), fixture.teamId()), "5", "0", "5", "0", "0", "100", "0", "0");
        mockMvc.perform(patch("/api/tasks/{id}", taskId).with(authenticated(fixture.leader())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                        {"expectedVersion":0,"estimatedMinutes":240,"assignees":[
                         {"userId":"%s","allocationPercent":25},{"userId":"%s","allocationPercent":75}]}
                        """.formatted(fixture.member(), fixture.colleague())))
                .andExpect(status().isOk());
        assertNumbers(summary(fixture.member(), fixture.teamId()), "8", "0", "2", "0", "0", "25", "0", "0");
        mockMvc.perform(patch("/api/tasks/{id}", taskId).with(authenticated(fixture.leader())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                        {"expectedVersion":1,"assignees":[{"userId":"%s","allocationPercent":100}]}
                        """.formatted(fixture.colleague())))
                .andExpect(status().isOk());
        assertNumbers(summary(fixture.member(), fixture.teamId()), "8", "0", "0", "0", "0", "0", "0", null);
        mockMvc.perform(delete("/api/tasks/{id}", taskId).param("expectedVersion", "2")
                        .with(authenticated(fixture.leader())).with(csrf()))
                .andExpect(status().isNoContent());
        assertNumbers(summary(fixture.member(), fixture.teamId()), "0", "0", "0", "0", null, null, null, null);
        createTask(fixture, 2, "TODO", Map.of(fixture.member(), 100));
        assertNumbers(summary(fixture.member(), fixture.teamId()), "2", "0", "2", "0", "0", "100", "0", "0");
    }

    @Test @DisplayName("미인증·잘못된 경로·없는 팀의 오류를 구분하고 성공 조회에는 CSRF를 요구하지 않는다")
    void distinguishesSessionPathAndResourceErrors() throws Exception {
        Fixture fixture = fixture();
        mockMvc.perform(get("/api/teams/{id}/my-work-summary", fixture.teamId()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        for (String invalidId : List.of("0", "-1", "invalid")) {
            mockMvc.perform(get("/api/teams/{id}/my-work-summary", invalidId).with(authenticated(fixture.member())))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(get("/api/teams/{id}/my-work-summary", Long.MAX_VALUE).with(authenticated(fixture.manager())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        summary(fixture.member(), fixture.teamId());
    }

    @Test @DisplayName("MANAGER 역할·다른 팀 소속·PENDING·REJECTED만으로 본인 현황을 조회할 수 없다")
    void rejectsUsersWithoutApprovedTeamMembership() throws Exception {
        Fixture fixture = fixture();
        UUID pending = createUser("pending");
        UUID rejected = createUser("rejected");
        UUID otherLeader = createUser("other");
        for (UUID userId : List.of(pending, rejected, otherLeader)) {
            spaceMembershipRepository.save(new SpaceMembership(fixture.spaceId(), userId, SpaceMemberRole.USER));
        }
        teamMembershipRepository.save(new TeamMembership(fixture.teamId(), fixture.spaceId(), pending, TeamMembershipStatus.PENDING, AS_OF));
        teamMembershipRepository.save(new TeamMembership(fixture.teamId(), fixture.spaceId(), rejected, TeamMembershipStatus.REJECTED, AS_OF));
        teamService.createTeam(otherLeader, fixture.spaceId(), "다른 팀");

        for (UUID userId : List.of(fixture.manager(), pending, rejected, otherLeader)) {
            mockMvc.perform(get("/api/teams/{id}/my-work-summary", fixture.teamId()).with(authenticated(userId)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
    }

    @Test @DisplayName("팀 삭제 동의로 쓰기가 동결돼도 본인 현황 조회는 유지하고 작업 활동을 변경하지 않는다")
    void preservesReadAccessAndActivityDuringDeletionFreeze() throws Exception {
        Fixture fixture = fixture();
        long taskId = createTask(fixture, 3, "TODO", Map.of(fixture.member(), 100));
        teamDeletionService.createDeletionRequest(fixture.leader(), fixture.teamId());
        JsonNode before = taskDetail(fixture.member(), taskId);

        assertNumbers(summary(fixture.member(), fixture.teamId()), "3", "0", "3", "0", "0", "100", "0", "0");

        assertThat(taskDetail(fixture.member(), taskId)).isEqualTo(before);
        mockMvc.perform(get("/api/teams/{id}/deletion-request", fixture.teamId()).with(authenticated(fixture.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workFrozen").value(true));
    }

    @Test @DisplayName("스페이스의 팀 구성이 고정되어도 현재 승인 팀원의 현황 조회는 유지한다")
    void preservesReadAccessWhenMembershipIsLocked() throws Exception {
        Fixture fixture = fixture();
        createTask(fixture, 3, "TODO", Map.of(fixture.member(), 100));
        jdbcTemplate.update("UPDATE spaces SET membership_locked_at=? WHERE id=?", AS_OF, fixture.spaceId());

        assertNumbers(summary(fixture.member(), fixture.teamId()), "3", "0", "3", "0", "0", "100", "0", "0");
    }

    @Test @DisplayName("완료·가중치·배분이 동시에 바뀌어도 한 시점의 합계와 비율만 반환한다")
    void returnsOneSnapshotDuringConcurrentChanges() throws Exception {
        Fixture fixture = fixture();
        long taskId = createTask(fixture, 2, "TODO", Map.of(fixture.member(), 50, fixture.colleague(), 50));
        CyclicBarrier start = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writer = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int change = 0; change < 40; change++) {
                    boolean completed = change % 2 == 0;
                    new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                        jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ? THEN updated_at ELSE NULL END, weight=? WHERE id=?", completed ? "DONE" : "TODO", completed, completed ? 8 : 2, taskId);
                        jdbcTemplate.update("UPDATE task_assignments SET allocation_percent=? WHERE task_id=? AND user_id=?",
                                completed ? 25 : 50, taskId, fixture.member());
                        jdbcTemplate.update("UPDATE task_assignments SET allocation_percent=? WHERE task_id=? AND user_id=?",
                                completed ? 75 : 50, taskId, fixture.colleague());
                    });
                }
                return null;
            });
            var reader = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int read = 0; read < 40; read++) {
                    JsonNode result = summary(fixture.member(), fixture.teamId());
                    if (result.get("teamTotalWeight").decimalValue().compareTo(BigDecimal.valueOf(2)) == 0) {
                        assertNumbers(result, "2", "0", "1", "0", "0", "50", "0", "0");
                    } else {
                        assertNumbers(result, "8", "8", "2", "2", "100", "25", "25", "100");
                    }
                }
                return null;
            });
            writer.get(15, TimeUnit.SECONDS);
            reader.get(15, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }

    private Fixture fixture() {
        UUID manager = createUser("manager");
        UUID leader = createUser("leader");
        UUID member = createUser("member");
        UUID colleague = createUser("colleague");
        var space = spaceService.createSpace(manager, "작업 현황 공간", null, AS_OF.plusDays(1), AS_OF.plusDays(30));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), AS_OF.minusDays(1), AS_OF.plusDays(1), 0L);
        for (UUID userId : List.of(leader, member, colleague)) spaceMembershipRepository.save(new SpaceMembership(space.getId(), userId, SpaceMemberRole.USER));
        var team = teamService.createTeam(leader, space.getId(), "작업 현황 팀");
        for (UUID userId : List.of(member, colleague)) teamMembershipRepository.save(new TeamMembership(team.id(), space.getId(), userId, TeamMembershipStatus.APPROVED, AS_OF));

        return new Fixture(manager, leader, member, colleague, space.getId(), team.id());
    }

    private UUID createUser(String name) {
        String subject = name + "-" + UUID.randomUUID();
        return authService.login(new GoogleIdentity(subject, subject + "@example.invalid", name)).id();
    }

    private long createTask(Fixture fixture, int weight, String taskStatus, Map<UUID, Integer> allocation) {
        var assignees = allocation.entrySet().stream().map(entry -> new TaskAssigneeRequest(entry.getKey(), entry.getValue())).toList();
        var task = taskCommandService.createTask(fixture.member(), fixture.teamId(), new CreateTaskRequest("집계 작업", "결과를 작성합니다.",
                weight * 30, AS_OF.minusDays(1), AS_OF.plusDays(5), assignees));
        // 조회 계약에 필요한 저장 상태를 준비한다. 완료 전이 자체는 별도 흐름 테스트에서 검증한다.
        jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ?='DONE' THEN updated_at ELSE NULL END WHERE id=?", taskStatus, taskStatus, task.id());
        return task.id();
    }

    private void createDueTask(Fixture fixture, String taskStatus, LocalDateTime dueAt, UUID assignee) {
        long taskId = createTask(fixture, 1, taskStatus, Map.of(assignee, 100));
        jdbcTemplate.update("UPDATE tasks SET due_at=? WHERE id=?", dueAt, taskId);
    }

    private JsonNode summary(UUID userId, Long teamId) throws Exception {
        String body = mockMvc.perform(get("/api/teams/{id}/my-work-summary", teamId).with(authenticated(userId)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(body);
    }

    private JsonNode taskDetail(UUID userId, long taskId) throws Exception {
        String body = mockMvc.perform(get("/api/tasks/{id}", taskId).with(authenticated(userId)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(body).get("task");
    }


    private RequestPostProcessor authenticated(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private void assertNumbers(JsonNode result, String... expected) {
        List<String> numericFields = FIELDS.subList(2, 10);
        assertThat(expected).hasSize(numericFields.size());
        for (int index = 0; index < expected.length; index++) {
            if (expected[index] == null) assertThat(result.get(numericFields.get(index)).isNull()).isTrue();
            else assertThat(result.get(numericFields.get(index)).decimalValue())
                    .as(numericFields.get(index)).isEqualByComparingTo(expected[index]);
        }
    }
}
