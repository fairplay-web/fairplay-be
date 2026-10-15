package com.fairplay.team;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.service.DeliverableService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.service.TaskService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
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
    private static final OffsetDateTime AS_OF = NOW.atOffset(ZoneOffset.UTC);
    private static final List<String> FIELDS = List.of("teamId", "asOf", "teamTotalWeight", "teamDoneWeight",
            "myAssignedWeight", "myDoneWeight", "teamProgressRate", "myAssignedShare", "myCompletedContributionRate",
            "myTaskCompletionRate", "myPendingApprovalCount", "myOverdueTaskCount");

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary Clock testClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired TeamMembershipRepository teamMembers;
    @Autowired TaskService tasks;
    @Autowired DeliverableService deliverables;
    @Autowired TeamDeletionService deletion;
    @Autowired PlatformTransactionManager transactions;

    private record Fixture(UUID manager, UUID leader, UUID member, UUID deputy, Long spaceId, Long teamId) {}

    @Test @DisplayName("팀 홈은 가중치·본인 배분으로 집계하고 세션 사용자만의 정확한 12필드를 반환한다")
    void returnsWeightedSummaryForCurrentUser() throws Exception {
        Fixture fixture = fixture();
        createTask(fixture, 8, "DONE", Map.of(fixture.member(), 50, fixture.deputy(), 50));
        createTask(fixture, 2, "DONE", Map.of(fixture.leader(), 100));
        createTask(fixture, 5, "PENDING_APPROVAL", Map.of(fixture.member(), 40, fixture.deputy(), 60));
        createTask(fixture, 5, "TODO", Map.of(fixture.deputy(), 100));
        Fixture otherTeam = fixture();
        createTask(otherTeam, 8, "DONE", Map.of(otherTeam.member(), 100));

        JsonNode summary = summary(fixture.member(), fixture.teamId());

        assertThat(summary.properties()).extracting(Entry::getKey).containsExactlyInAnyOrderElementsOf(FIELDS);
        assertThat(summary.get("teamId").asLong()).isEqualTo(fixture.teamId());
        assertThat(summary.get("asOf").asText()).isEqualTo("2026-10-14T05:30:00Z");
        assertNumbers(summary, "20", "10", "6", "4", "50", "30", "20", "66.67");
        assertThat(summary.get("myPendingApprovalCount").asInt()).isEqualTo(1);
        assertThat(summary.get("myOverdueTaskCount").asInt()).isZero();
        JsonNode leader = summary(fixture.leader(), fixture.teamId());
        assertNumbers(leader, "20", "10", "2", "2", "50", "10", "10", "100");
        JsonNode deputy = summary(fixture.deputy(), fixture.teamId());
        assertNumbers(deputy, "20", "10", "12", "4", "50", "60", "20", "33.33");
    }

    @Test @DisplayName("공동 배분의 소수 분량을 버리지 않고 최종 비율만 반올림한다")
    void preservesFractionalAllocation() throws Exception {
        Fixture fixture = fixture();
        createTask(fixture, 1, "DONE", Map.of(fixture.member(), 33, fixture.deputy(), 67));
        createTask(fixture, 2, "TODO", Map.of(fixture.member(), 33, fixture.deputy(), 67));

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
        jdbc.update("DELETE FROM team_memberships WHERE team_id=? AND user_id<>?", fixture.teamId(), fixture.leader());
        jdbc.update("UPDATE spaces SET team_building_closes_at=? WHERE id=?", AS_OF.minusMinutes(1), fixture.spaceId());

        JsonNode summary = summary(fixture.leader(), fixture.teamId());

        assertThat(summary.properties()).extracting(Entry::getKey).containsExactlyInAnyOrderElementsOf(FIELDS);
        assertNumbers(summary, "0", "0", "0", "0", null, null, null, null);
        assertThat(summary.get("myPendingApprovalCount").asInt()).isZero();
        assertThat(summary.get("myOverdueTaskCount").asInt()).isZero();
    }

    @Test @DisplayName("팀 작업이 있어도 미담당자는 담당·완료 비중0과 본인 완료율 null을 받는다")
    void returnsUnassignedSummary() throws Exception {
        Fixture fixture = fixture();
        createTask(fixture, 8, "DONE", Map.of(fixture.member(), 100));

        JsonNode summary = summary(fixture.leader(), fixture.teamId());

        assertNumbers(summary, "8", "8", "0", "0", "100", "0", "0", null);
        assertThat(summary.get("myPendingApprovalCount").asInt()).isZero();
        assertThat(summary.get("myOverdueTaskCount").asInt()).isZero();
    }

    @Test @DisplayName("수행 지연은 기한 지난 TODO·IN_PROGRESS만 세고 동일 시각·승인 대기·DONE을 제외한다")
    void appliesOverdueStateAndTimeBoundaries() throws Exception {
        Fixture fixture = fixture();
        OffsetDateTime before = AS_OF.minusNanos(1000);
        createDueTask(fixture, "TODO", before, fixture.member());
        createDueTask(fixture, "TODO", AS_OF, fixture.member());
        createDueTask(fixture, "TODO", AS_OF.plusNanos(1000), fixture.member());
        createDueTask(fixture, "IN_PROGRESS", before, fixture.member());
        createDueTask(fixture, "PENDING_APPROVAL", before, fixture.member());
        createDueTask(fixture, "DONE", before, fixture.member());
        createDueTask(fixture, "TODO", before, fixture.deputy());

        JsonNode summary = summary(fixture.member(), fixture.teamId());

        assertThat(summary.get("myOverdueTaskCount").asInt()).isEqualTo(2);
        assertThat(summary.get("myPendingApprovalCount").asInt()).isEqualTo(1);
        assertNumbers(summary, "7", "1", "6", "1", "14.29", "85.71", "14.29", "16.67");
    }

    @Test @DisplayName("완료 요청은 승인 대기로만 집계하고 반려는 수행 지연 재판단, 최종 승인은 완료 분량으로 반영한다")
    void reflectsRequestRejectionAndApproval() throws Exception {
        Fixture fixture = fixture();
        long taskId = createTask(fixture, 8, "TODO", Map.of(fixture.member(), 100));
        mvc.perform(patch("/api/tasks/{id}", taskId).with(authenticated(fixture.member())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk());
        deliverables.create(fixture.member(), fixture.teamId(),
                new CreateDeliverableRequest(taskId, "완료 자료", null, DeliverableCategory.OTHER, "작업 결과를 정리한 자료입니다."));
        jdbc.update("UPDATE tasks SET due_at=? WHERE id=?", AS_OF.minusSeconds(1), taskId);
        long approvalId = requestCompletion(fixture.member(), taskId);
        JsonNode pending = summary(fixture.member(), fixture.teamId());
        assertNumbers(pending, "8", "0", "8", "0", "0", "100", "0", "0");
        assertThat(pending.get("myPendingApprovalCount").asInt()).isEqualTo(1);
        assertThat(pending.get("myOverdueTaskCount").asInt()).isZero();

        mvc.perform(post("/api/approvals/{id}/reject", approvalId).with(authenticated(fixture.leader())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"결과 설명과 정책 반영 내용을 보완해주세요.\"}"))
                .andExpect(status().isOk());
        JsonNode rejected = summary(fixture.member(), fixture.teamId());
        assertThat(rejected.get("myPendingApprovalCount").asInt()).isZero();
        assertThat(rejected.get("myOverdueTaskCount").asInt()).isEqualTo(1);
        assertThat(rejected.get("myDoneWeight").decimalValue()).isEqualByComparingTo("0");

        long nextApprovalId = requestCompletion(fixture.member(), taskId);
        mvc.perform(post("/api/approvals/{id}/approve", nextApprovalId).with(authenticated(fixture.leader())).with(csrf()))
                .andExpect(status().isOk());
        JsonNode approved = summary(fixture.member(), fixture.teamId());
        assertNumbers(approved, "8", "8", "8", "8", "100", "100", "100", "100");
        assertThat(approved.get("myPendingApprovalCount").asInt()).isZero();
        assertThat(approved.get("myOverdueTaskCount").asInt()).isZero();
    }

    @Test @DisplayName("현재 가중치·배분 변경과 담당 제외·작업 추가·삭제를 즉시 집계한다")
    void reflectsCurrentTaskAndAssignmentChanges() throws Exception {
        Fixture fixture = fixture();
        long taskId = createTask(fixture, 5, "TODO", Map.of(fixture.member(), 100));
        assertNumbers(summary(fixture.member(), fixture.teamId()), "5", "0", "5", "0", "0", "100", "0", "0");
        mvc.perform(patch("/api/tasks/{id}", taskId).with(authenticated(fixture.leader())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                        {"expectedVersion":0,"weight":8,"assignees":[
                         {"userId":"%s","allocationPercent":25},{"userId":"%s","allocationPercent":75}]}
                        """.formatted(fixture.member(), fixture.deputy())))
                .andExpect(status().isOk());
        assertNumbers(summary(fixture.member(), fixture.teamId()), "8", "0", "2", "0", "0", "25", "0", "0");
        mvc.perform(patch("/api/tasks/{id}", taskId).with(authenticated(fixture.leader())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                        {"expectedVersion":1,"assignees":[{"userId":"%s","allocationPercent":100}]}
                        """.formatted(fixture.deputy())))
                .andExpect(status().isOk());
        assertNumbers(summary(fixture.member(), fixture.teamId()), "8", "0", "0", "0", "0", "0", "0", null);
        mvc.perform(delete("/api/tasks/{id}", taskId).param("expectedVersion", "2")
                        .with(authenticated(fixture.leader())).with(csrf()))
                .andExpect(status().isNoContent());
        assertNumbers(summary(fixture.member(), fixture.teamId()), "0", "0", "0", "0", null, null, null, null);
        createTask(fixture, 2, "TODO", Map.of(fixture.member(), 100));
        assertNumbers(summary(fixture.member(), fixture.teamId()), "2", "0", "2", "0", "0", "100", "0", "0");
    }

    @Test @DisplayName("미인증·잘못된 경로·없는 팀의 오류를 구분하고 성공 조회에는 CSRF를 요구하지 않는다")
    void distinguishesSessionPathAndResourceErrors() throws Exception {
        Fixture fixture = fixture();
        mvc.perform(get("/api/teams/{id}/my-work-summary", fixture.teamId()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        for (String invalidId : List.of("0", "-1", "invalid")) {
            mvc.perform(get("/api/teams/{id}/my-work-summary", invalidId).with(authenticated(fixture.member())))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(get("/api/teams/{id}/my-work-summary", Long.MAX_VALUE).with(authenticated(fixture.manager())))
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
            spaceMembers.save(new SpaceMembership(fixture.spaceId(), userId, SpaceMemberRole.USER));
        }
        teamMembers.save(new TeamMembership(fixture.teamId(), fixture.spaceId(), pending, TeamMembershipStatus.PENDING, AS_OF));
        teamMembers.save(new TeamMembership(fixture.teamId(), fixture.spaceId(), rejected, TeamMembershipStatus.REJECTED, AS_OF));
        teams.createTeam(otherLeader, fixture.spaceId(), "다른 팀");

        for (UUID userId : List.of(fixture.manager(), pending, rejected, otherLeader)) {
            mvc.perform(get("/api/teams/{id}/my-work-summary", fixture.teamId()).with(authenticated(userId)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
    }

    @Test @DisplayName("팀 삭제 동의로 쓰기가 동결돼도 본인 현황 조회는 유지하고 작업 활동을 변경하지 않는다")
    void preservesReadAccessAndActivityDuringDeletionFreeze() throws Exception {
        Fixture fixture = fixture();
        long taskId = createTask(fixture, 3, "TODO", Map.of(fixture.member(), 100));
        deletion.createDeletionRequest(fixture.leader(), fixture.teamId());
        JsonNode before = taskDetail(fixture.member(), taskId);

        assertNumbers(summary(fixture.member(), fixture.teamId()), "3", "0", "3", "0", "0", "100", "0", "0");

        assertThat(taskDetail(fixture.member(), taskId)).isEqualTo(before);
        mvc.perform(get("/api/teams/{id}/deletion-request", fixture.teamId()).with(authenticated(fixture.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workFrozen").value(true));
    }

    @Test @DisplayName("스페이스의 팀 구성이 고정되어도 현재 승인 팀원의 현황 조회는 유지한다")
    void preservesReadAccessWhenMembershipIsLocked() throws Exception {
        Fixture fixture = fixture();
        createTask(fixture, 3, "TODO", Map.of(fixture.member(), 100));
        jdbc.update("UPDATE spaces SET membership_locked_at=? WHERE id=?", AS_OF, fixture.spaceId());

        assertNumbers(summary(fixture.member(), fixture.teamId()), "3", "0", "3", "0", "0", "100", "0", "0");
    }

    @Test @DisplayName("승인·가중치·배분이 동시에 바뀌어도 한 시점의 합계와 비율만 반환한다")
    void returnsOneSnapshotDuringConcurrentChanges() throws Exception {
        Fixture fixture = fixture();
        long taskId = createTask(fixture, 2, "TODO", Map.of(fixture.member(), 50, fixture.deputy(), 50));
        CyclicBarrier start = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writer = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int change = 0; change < 40; change++) {
                    boolean completed = change % 2 == 0;
                    new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
                        jdbc.update("UPDATE tasks SET status=?, weight=? WHERE id=?", completed ? "DONE" : "TODO", completed ? 8 : 2, taskId);
                        jdbc.update("UPDATE task_assignments SET allocation_percent=? WHERE task_id=? AND user_id=?",
                                completed ? 25 : 50, taskId, fixture.member());
                        jdbc.update("UPDATE task_assignments SET allocation_percent=? WHERE task_id=? AND user_id=?",
                                completed ? 75 : 50, taskId, fixture.deputy());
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
        UUID deputy = createUser("deputy");
        var space = spaces.createSpace(manager, "작업 현황 공간", null, AS_OF.plusDays(1), AS_OF.plusDays(30));
        spaces.updateTeamBuildingPeriod(manager, space.getId(), AS_OF.minusDays(1), AS_OF.plusDays(1), 0L);
        for (UUID userId : List.of(leader, member, deputy)) spaceMembers.save(new SpaceMembership(space.getId(), userId, SpaceMemberRole.USER));
        var team = teams.createTeam(leader, space.getId(), "작업 현황 팀");
        for (UUID userId : List.of(member, deputy)) teamMembers.save(new TeamMembership(team.id(), space.getId(), userId, TeamMembershipStatus.APPROVED, AS_OF));
        teams.assignDeputy(leader, team.id(), deputy);
        return new Fixture(manager, leader, member, deputy, space.getId(), team.id());
    }

    private UUID createUser(String name) {
        String subject = name + "-" + UUID.randomUUID();
        return auth.login(new GoogleIdentity(subject, subject + "@example.invalid", name)).id();
    }

    private long createTask(Fixture fixture, int weight, String taskStatus, Map<UUID, Integer> allocation) {
        UUID reviewer = List.of(fixture.leader(), fixture.deputy(), fixture.member()).stream()
                .filter(userId -> !allocation.containsKey(userId)).findFirst().orElse(fixture.leader());
        var assignees = allocation.entrySet().stream().map(entry -> new TaskAssigneeRequest(entry.getKey(), entry.getValue())).toList();
        var task = tasks.createTask(fixture.member(), fixture.teamId(), new CreateTaskRequest("집계 작업", "결과를 작성합니다.",
                weight, AS_OF.minusDays(1), AS_OF.plusDays(5), assignees, reviewer));
        // 조회 계약에 필요한 저장 상태를 준비한다. 승인 전이 자체는 별도 흐름 테스트에서 검증한다.
        jdbc.update("UPDATE tasks SET status=? WHERE id=?", taskStatus, task.id());
        return task.id();
    }

    private void createDueTask(Fixture fixture, String taskStatus, OffsetDateTime dueAt, UUID assignee) {
        long taskId = createTask(fixture, 1, taskStatus, Map.of(assignee, 100));
        jdbc.update("UPDATE tasks SET due_at=? WHERE id=?", dueAt, taskId);
    }

    private JsonNode summary(UUID userId, Long teamId) throws Exception {
        String body = mvc.perform(get("/api/teams/{id}/my-work-summary", teamId).with(authenticated(userId)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body);
    }

    private JsonNode taskDetail(UUID userId, long taskId) throws Exception {
        String body = mvc.perform(get("/api/tasks/{id}", taskId).with(authenticated(userId)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("task");
    }

    private long requestCompletion(UUID userId, long taskId) throws Exception {
        long version = taskDetail(userId, taskId).get("version").asLong();
        String body = mvc.perform(post("/api/tasks/{id}/completion-requests", taskId).with(authenticated(userId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":" + version + "}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("id").asLong();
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
