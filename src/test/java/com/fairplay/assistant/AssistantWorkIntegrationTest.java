package com.fairplay.assistant;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class AssistantWorkIntegrationTest extends PostgresIntegrationTest {
    protected static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 10, 12, 0);
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired TeamMembershipRepository teamMembers;
    @Autowired TaskRepository tasks;
    @Autowired TaskAssignmentRepository assignments;
    @MockitoBean Clock clock;
    UUID manager, leader, colleague, unassigned;
    long spaceId, teamId;

    @BeforeEach
    void fixture() {
        when(clock.getZone()).thenReturn(ZoneId.of("Asia/Seoul"));
        when(clock.instant()).thenReturn(NOW.atZone(ZoneId.of("Asia/Seoul")).toInstant());
        manager = user("관리자");
        leader = user("리더");
        colleague = user("팀원");
        unassigned = user("미소속");
        var space = spaces.createSpace(manager, "Assistant", null, NOW.minusDays(30), NOW.plusDays(30));
        spaceId = space.getId();
        spaces.updateTeamBuildingPeriod(manager, spaceId, NOW.minusDays(1), NOW.plusDays(1), 0L);
        for (UUID id : List.of(leader, colleague, unassigned)) {
            spaceMembers.save(new SpaceMembership(spaceId, id, SpaceMemberRole.USER, NOW.minusDays(1)));
        }
        teamId = teams.createTeam(leader, spaceId, "첫 팀").id();
        teamMembers.save(new TeamMembership(teamId, spaceId, colleague, TeamMembershipStatus.APPROVED, NOW));
    }

    @Test @DisplayName("지연과 24시간 임박 경계를 중복 없이 집계하고 먼 미완료 작업과 공동 담당자를 조회한다")
    void deadlineAndIncompleteContracts() throws Exception {
        long overdue = task("지연", "TODO", NOW.minusSeconds(1), 4, Map.of(leader, 50, colleague, 50));
        long exact = task("정각", "IN_PROGRESS", NOW, 2, Map.of(leader, 100));
        task("24시간", "REVISING", NOW.plusHours(24), 2, Map.of(leader, 100));
        long far = task("먼 작업", "TODO", NOW.plusDays(5), 2, Map.of(colleague, 100));
        task("완료", "DONE", NOW.minusDays(1), 5, Map.of(leader, 100));
        var delayed = read(request(leader, "tasks").param("filter", "OVERDUE"));
        assertThat(delayed.path("totalCount").asLong()).isEqualTo(1);
        assertThat(delayed.path("items").get(0).path("taskId").asLong()).isEqualTo(overdue);
        assertThat(delayed.path("items").get(0).path("assignees").size()).isEqualTo(2);
        var soon = read(request(leader, "tasks").param("filter", "DUE_SOON"));
        assertThat(soon.path("totalCount").asLong()).isEqualTo(2);
        assertThat(soon.path("items").get(0).path("taskId").asLong()).isEqualTo(exact);
        var all = read(request(leader, "tasks").param("scope", "TEAM").param("assigneeId", colleague.toString())
                .param("filter", "INCOMPLETE").param("page", "1").param("size", "1"));
        assertThat(all.path("totalCount").asLong()).isEqualTo(2);
        assertThat(all.path("items").get(0).path("taskId").asLong()).isEqualTo(far);
    }

    @Test @DisplayName("작업량은 현재 승인 팀원과 미완료 배분만 합산하고 작업이 없으면 비율은 null이다")
    void workloadSharesAndEmptyValues() throws Exception {
        var empty = read(request(leader, "workloads").param("teamId", "" + teamId));
        assertThat(empty.path("teamRemainingWorkload").decimalValue()).isZero();
        assertThat(empty.path("members").get(0).path("remainingPercent").isNull()).isTrue();
        task("공동", "TODO", NOW.plusDays(5), 8, Map.of(leader, 25, colleague, 75));
        task("완료", "DONE", NOW, 8, Map.of(leader, 100));
        var result = read(request(manager, "workloads").param("teamId", "" + teamId));
        assertThat(result.path("teamRemainingWorkload").decimalValue()).isEqualByComparingTo("8");
        assertThat(result.path("members").get(0).path("userId").asText()).isEqualTo(colleague.toString());
        assertThat(result.path("members").get(0).path("remainingPercent").decimalValue()).isEqualByComparingTo("75");
        assertThat(result.path("members").get(1).path("remainingWorkload").decimalValue()).isEqualByComparingTo("2");
    }

    @Test @DisplayName("팀 미소속 참여자의 내 작업은 빈 응답이고 관리자 관점과 다른 팀은 권한으로 제한한다")
    void rolesAndUnassignedMembers() throws Exception {
        assertThat(read(request(unassigned, "tasks").param("filter", "INCOMPLETE")).path("totalCount").asLong()).isZero();
        mvc.perform(request(leader, "tasks").param("view", "MANAGER").param("filter", "INCOMPLETE"))
                .andExpect(status().isForbidden());
        mvc.perform(request(unassigned, "workloads").param("teamId", "" + teamId)).andExpect(status().isForbidden());
        var second = teams.createTeam(manager, spaceId, "둘째 팀");
        mvc.perform(request(leader, "tasks").param("teamId", second.id().toString()).param("filter", "INCOMPLETE"))
                .andExpect(status().isForbidden());
        var managed = read(request(manager, "tasks").param("filter", "INCOMPLETE"));
        assertThat(managed.path("scope").asText()).isEqualTo("SPACE");
        assertThat(read(request(manager, "tasks").param("view", "MEMBER").param("filter", "INCOMPLETE"))
                .path("teamId").asLong()).isEqualTo(second.id());
    }

    @Test @DisplayName("조회는 업무 마감과 1인 팀에서도 유지하고 페이지·필터·인증을 검증한다")
    void restrictionAndInputContracts() throws Exception {
        task("지연", "TODO", NOW.minusMinutes(1), 1, Map.of(leader, 100));
        jdbc.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?", teamId, colleague);
        var result = read(request(leader, "tasks").param("filter", "OVERDUE"));
        assertThat(result.path("items").get(0).path("workRestrictionReasons").toString()).contains("INSUFFICIENT_TEAM_MEMBERS");
        mvc.perform(get("/api/spaces/{id}/assistant/tasks", spaceId).param("filter", "INCOMPLETE"))
                .andExpect(status().isUnauthorized());
        mvc.perform(request(leader, "tasks").param("filter", "INVALID")).andExpect(status().isBadRequest());
        mvc.perform(request(leader, "tasks").param("filter", "INCOMPLETE").param("page", "-1"))
                .andExpect(status().isBadRequest());
        mvc.perform(request(leader, "tasks").param("filter", "INCOMPLETE").param("scope", "SPACE"))
                .andExpect(status().isBadRequest());
        mvc.perform(request(leader, "tasks").param("filter", "INCOMPLETE").param("assigneeId", colleague.toString()))
                .andExpect(status().isBadRequest());
    }

    private long task(String title, String status, LocalDateTime dueAt, int weight, Map<UUID, Integer> allocation) {
        var task = tasks.saveAndFlush(new Task(teamId, title, "계약 확인 자료", weight, NOW.minusDays(3), dueAt, NOW.minusDays(3)));
        assignments.saveAllAndFlush(allocation.entrySet().stream()
                .map(entry -> new TaskAssignment(task.getId(), entry.getKey(), entry.getValue())).toList());
        jdbc.update("UPDATE tasks SET status=?,completed_at=? WHERE id=?", status, status.equals("DONE") ? NOW : null, task.getId());
        return task.getId();
    }

    private UUID user(String name) {
        String subject = UUID.randomUUID().toString();
        return auth.login(new GoogleIdentity(subject, subject + "@example.invalid", name)).id();
    }

    private MockHttpServletRequestBuilder request(UUID id, String endpoint) {
        return get("/api/spaces/{id}/assistant/" + endpoint, spaceId)
                .with(authentication(UsernamePasswordAuthenticationToken.authenticated(id.toString(), null, List.of())));
    }

    private JsonNode read(MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
}
