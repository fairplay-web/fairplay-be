package com.fairplay.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.service.AuthService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.entity.SpaceStatus;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TaskIntegrationTest extends PostgresIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired AuthService auth;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;

    @BeforeEach
    void resetDatabase() {
        jdbc.update("DELETE FROM task_assignments");
        jdbc.update("DELETE FROM tasks");
        jdbc.update("DELETE FROM team_memberships");
        jdbc.update("DELETE FROM teams");
        jdbc.update("DELETE FROM space_join_codes");
        jdbc.update("DELETE FROM space_memberships");
        jdbc.update("DELETE FROM spaces");
        jdbc.update("DELETE FROM spring_session");
        users.deleteAll();
    }

    @Test
    void approvedTeamMemberCanCreateViewAndUpdateTask() throws Exception {
        TeamFixture fixture = createTeamFixture();

        long taskId = createTask(fixture.leaderId(), fixture.team().getId(),
                assignments(fixture.leaderId(), 60, fixture.memberId(), 40));

        mvc.perform(get("/api/teams/{teamId}/tasks", fixture.team().getId())
                        .with(authenticated(fixture.memberId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(taskId))
                .andExpect(jsonPath("$[0].status").value("TODO"))
                .andExpect(jsonPath("$[0].assignees[0].allocationPercent").value(60))
                .andExpect(jsonPath("$[0].assignees[1].allocationPercent").value(40));

        mvc.perform(patch("/api/tasks/{taskId}", taskId)
                        .with(authenticated(fixture.memberId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "weight": 5,
                                  "status": "IN_PROGRESS",
                                  "assignees": [{"userId": "%s", "allocationPercent": 100}]
                                }
                                """.formatted(fixture.memberId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.weight").value(5))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignees[0].userId").value(fixture.memberId().toString()))
                .andExpect(jsonPath("$.assignees[0].allocationPercent").value(100));

        assertThat(jdbc.queryForObject(
                "SELECT allocation_percent FROM task_assignments WHERE task_id = ?", Integer.class, taskId))
                .isEqualTo(100);
    }

    @Test
    void nonTeamMemberCannotReadOrCreateTasks() throws Exception {
        TeamFixture fixture = createTeamFixture();
        UUID spaceOnlyMember = createUser("space-only");
        spaceMembershipRepository.save(new SpaceMembership(
                fixture.space().getId(), spaceOnlyMember, SpaceMemberRole.USER));

        mvc.perform(get("/api/teams/{teamId}/tasks", fixture.team().getId())
                        .with(authenticated(spaceOnlyMember)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mvc.perform(post("/api/teams/{teamId}/tasks", fixture.team().getId())
                        .with(authenticated(spaceOnlyMember)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(assignments(fixture.leaderId(), 100))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void taskCreationValidatesWeightAndAssigneeAllocation() throws Exception {
        TeamFixture fixture = createTeamFixture();

        mvc.perform(post("/api/teams/{teamId}/tasks", fixture.team().getId())
                        .with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "title": "API 구현",
                                  "description": "작업 API 구현",
                                  "weight": 4,
                                  "dueAt": "2026-10-01T18:00:00",
                                  "assignees": [{"userId": "%s", "allocationPercent": 100}]
                                }
                                """.formatted(fixture.leaderId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TASK_WEIGHT"));

        mvc.perform(post("/api/teams/{teamId}/tasks", fixture.team().getId())
                        .with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(assignments(fixture.leaderId(), 70))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TASK_ASSIGNEES"));
    }

    @Test
    void taskApisRequireAnAuthenticatedSessionAndDoNotAllowApprovalStates() throws Exception {
        TeamFixture fixture = createTeamFixture();

        mvc.perform(post("/api/teams/{teamId}/tasks", fixture.team().getId()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(assignments(fixture.leaderId(), 100))))
                .andExpect(status().isUnauthorized());

        long taskId = createTask(fixture.leaderId(), fixture.team().getId(),
                assignments(fixture.leaderId(), 100));
        mvc.perform(patch("/api/tasks/{taskId}", taskId)
                        .with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PENDING_APPROVAL\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TASK_STATUS"));
    }

    private TeamFixture createTeamFixture() {
        UUID leaderId = createUser("leader");
        UUID memberId = createUser("member");
        Space space = spaceService.createSpace(
                leaderId,
                "캡스톤 스페이스",
                "설명",
                LocalDateTime.of(2026, 9, 1, 9, 0),
                LocalDateTime.of(2026, 12, 20, 18, 0),
                SpaceStatus.PRIVATE
        );
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), memberId, SpaceMemberRole.USER));
        Team team = teamService.createTeam(leaderId, space.getId(), "공정한 팀");
        teamMembershipRepository.save(new TeamMembership(
                team.getId(), space.getId(), memberId, TeamMembershipStatus.APPROVED));
        return new TeamFixture(space, team, leaderId, memberId);
    }

    private UUID createUser(String subject) {
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private long createTask(UUID userId, long teamId, List<Assignment> assignments) throws Exception {
        String response = mvc.perform(post("/api/teams/{teamId}/tasks", teamId)
                        .with(authenticated(userId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(assignments)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return mapper.readTree(response).get("id").asLong();
    }

    private List<Assignment> assignments(UUID firstUserId, int firstAllocation,
            UUID secondUserId, int secondAllocation) {
        return List.of(new Assignment(firstUserId, firstAllocation), new Assignment(secondUserId, secondAllocation));
    }

    private List<Assignment> assignments(UUID userId, int allocation) {
        return List.of(new Assignment(userId, allocation));
    }

    private String createTaskBody(List<Assignment> assignments) {
        String assignees = assignments.stream()
                .map(assignment -> "{\"userId\":\"" + assignment.userId()
                        + "\",\"allocationPercent\":" + assignment.allocationPercent() + "}")
                .collect(Collectors.joining(","));
        return """
                {
                  "title": "작업 API 구현",
                  "description": "팀 작업 API를 구현합니다.",
                  "weight": 3,
                  "dueAt": "2026-10-01T18:00:00",
                  "assignees": [%s]
                }
                """.formatted(assignees);
    }

    private RequestPostProcessor authenticated(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                userId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private record TeamFixture(Space space, Team team, UUID leaderId, UUID memberId) {
    }

    private record Assignment(UUID userId, int allocationPercent) {
    }
}
