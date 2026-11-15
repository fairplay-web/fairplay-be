package com.fairplay.task;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.service.AuthService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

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

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired UserRepository userRepository;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;

    @Test
    @DisplayName("승인 팀원이 생성·조회하고 담당 리더가 상세·상태·배분을 수정한다")
    void approvedTeamMemberCanCreateViewAndUpdateTask() throws Exception {
        TeamFixture fixture = createTeamFixture();

        long taskId = createTask(fixture.leaderId(), fixture.team().id(),
                assignments(fixture.leaderId(), 60, fixture.memberId(), 40));

        mockMvc.perform(get("/api/teams/{teamId}/tasks", fixture.team().id())
                        .with(authenticated(fixture.memberId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(taskId))
                .andExpect(jsonPath("$[0].status").value("TODO"))
                .andExpect(jsonPath("$[0].assignees[0].allocationPercent").value(60))
                .andExpect(jsonPath("$[0].assignees[1].allocationPercent").value(40));

        mockMvc.perform(patch("/api/tasks/{taskId}", taskId)
                        .with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "expectedVersion": 0,
                                  "estimatedMinutes": 150,
                                  "status": "IN_PROGRESS",
                                  "assignees": [{"userId": "%s", "allocationPercent": 100}]
                                }
                                """.formatted(fixture.memberId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.weight").value(5))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignees[0].userId").value(fixture.memberId().toString()))
                .andExpect(jsonPath("$.assignees[0].allocationPercent").value(100));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT allocation_percent FROM task_assignments WHERE task_id = ?", Integer.class, taskId))
                .isEqualTo(100);
    }

    @Test
    @DisplayName("스페이스 회원이라도 승인 팀원이 아니면 작업 조회·생성이 금지된다")
    void nonTeamMemberCannotReadOrCreateTasks() throws Exception {
        TeamFixture fixture = createTeamFixture();
        UUID spaceOnlyMember = createUser("space-only");
        spaceMembershipRepository.save(new SpaceMembership(
                fixture.space().getId(), spaceOnlyMember, SpaceMemberRole.USER));

        mockMvc.perform(get("/api/teams/{teamId}/tasks", fixture.team().id())
                        .with(authenticated(spaceOnlyMember)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(post("/api/teams/{teamId}/tasks", fixture.team().id())
                        .with(authenticated(spaceOnlyMember)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(fixture.team().id(), assignments(fixture.leaderId(), 100))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    @DisplayName("작업 생성은 30분 단위 예상 시간과 총배분 100을 검증한다")
    void taskCreationValidatesEstimatedMinutesAndAssigneeAllocation() throws Exception {
        TeamFixture fixture = createTeamFixture();

        mockMvc.perform(post("/api/teams/{teamId}/tasks", fixture.team().id())
                        .with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "title": "API 구현",
                                  "description": "작업 API 구현",
                                  "estimatedMinutes": 45,
                                  "startAt": "2026-09-01T09:00:00",
                                  "dueAt": "2026-10-01T18:00:00",
                                  "assignees": [{"userId": "%s", "allocationPercent": 100}]
                                }
                                """.formatted(fixture.memberId(), fixture.leaderId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TASK_ESTIMATED_MINUTES"));

        mockMvc.perform(post("/api/teams/{teamId}/tasks", fixture.team().id())
                        .with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(fixture.team().id(), assignments(fixture.leaderId(), 70))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TASK_ASSIGNEES"));
    }

    @Test
    @DisplayName("작업 API는 인증을 요구하고 정의하지 않은 상태 변경을 거절한다")
    void taskApisRequireAnAuthenticatedSessionAndValidStates() throws Exception {
        TeamFixture fixture = createTeamFixture();

        mockMvc.perform(post("/api/teams/{teamId}/tasks", fixture.team().id()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(fixture.team().id(), assignments(fixture.leaderId(), 100))))
                .andExpect(status().isUnauthorized());

        long taskId = createTask(fixture.leaderId(), fixture.team().id(),
                assignments(fixture.leaderId(), 100));
        mockMvc.perform(patch("/api/tasks/{taskId}", taskId)
                        .with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":0,\"status\":\"UNKNOWN\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    @DisplayName("부분 수정은 생략 필드를 보존하고 빈 문자열과 빈 요청을 거절한다")
    void partialStringAndDueDateUpdateRetainsOtherFieldsAndRejectsBlankStrings() throws Exception {
        TeamFixture fixture = createTeamFixture();
        long task = createTask(fixture.leaderId(), fixture.team().id(), assignments(fixture.leaderId(), 100));
        mockMvc.perform(patch("/api/tasks/" + task).with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":0,\"title\":\"수정한 제목\",\"dueAt\":\"2026-10-10T18:00:00\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("수정한 제목"))
                .andExpect(jsonPath("$.description").value("팀 작업 API를 구현합니다."))
                .andExpect(jsonPath("$.dueAt").value("2026-10-10T18:00:00"))
                .andExpect(jsonPath("$.createdAt", org.hamcrest.Matchers.matchesPattern("[0-9-]+T[0-9:.]+")))
                .andExpect(jsonPath("$.updatedAt", org.hamcrest.Matchers.matchesPattern("[0-9-]+T[0-9:.]+")));
        for (String field : List.of("title", "description")) {
            mockMvc.perform(patch("/api/tasks/" + task).with(authenticated(fixture.leaderId())).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":1,\"" + field + "\":\"   \"}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(patch("/api/tasks/" + task).with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":1}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TASK_UPDATE_REQUIRED"));
    }

    @Test
    @DisplayName("null 담당자와 없는 작업을 공통 오류로 처리한다")
    void nullAssigneeIsRejectedAndMissingTaskReturnsJsonNotFound() throws Exception {
        TeamFixture fixture = createTeamFixture();
        var request = jsonMapper.readTree(createTaskBody(fixture.team().id(), assignments(fixture.leaderId(), 100)));
        ((tools.jackson.databind.node.ArrayNode) request.get("assignees")).removeAll().addNull();
        mockMvc.perform(post("/api/teams/" + fixture.team().id() + "/tasks")
                        .with(authenticated(fixture.leaderId())).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(patch("/api/tasks/999999").with(authenticated(fixture.leaderId())).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"수정\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
    }

    private TeamFixture createTeamFixture() {
        UUID leaderId = createUser("leader");
        UUID memberId = createUser("member");
        Space space = spaceService.createSpace(
                leaderId,
                "캡스톤 스페이스",
                "설명",
                LocalDateTime.of(2026, 9, 1, 9, 0, 0, 0),
                LocalDateTime.of(2026, 12, 20, 18, 0, 0, 0)
        );
        spaceService.updateTeamBuildingPeriod(leaderId, space.getId(),
                LocalDateTime.now(ZoneOffset.ofHours(9)).minusDays(1),
                LocalDateTime.now(ZoneOffset.ofHours(9)).plusDays(1), 0L);
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), memberId, SpaceMemberRole.USER));
        TeamDetailResponse team = teamService.createTeam(leaderId, space.getId(), "공정한 팀");
        teamMembershipRepository.save(new TeamMembership(
                team.id(), space.getId(), memberId, TeamMembershipStatus.APPROVED));
        return new TeamFixture(space, team, leaderId, memberId);
    }

    private UUID createUser(String subject) {
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private long createTask(UUID userId, long teamId, List<Assignment> assignments) throws Exception {
        String response = mockMvc.perform(post("/api/teams/{teamId}/tasks", teamId)
                        .with(authenticated(userId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTaskBody(teamId, assignments)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return jsonMapper.readTree(response).get("id").asLong();
    }

    private List<Assignment> assignments(UUID firstUserId, int firstAllocation,
            UUID secondUserId, int secondAllocation) {
        return List.of(new Assignment(firstUserId, firstAllocation), new Assignment(secondUserId, secondAllocation));
    }

    private List<Assignment> assignments(UUID userId, int allocation) {
        return List.of(new Assignment(userId, allocation));
    }

    private String createTaskBody(long teamId, List<Assignment> assignments) {
        UUID leader = jdbcTemplate.queryForObject("SELECT leader_id FROM teams WHERE id=?", UUID.class, teamId);
        UUID otherMember = teamMembershipRepository.findByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED).stream()
                .map(TeamMembership::getUserId)
                .filter(candidate -> assignments.stream().noneMatch(a -> a.userId().equals(candidate)))
                .findFirst().orElse(leader);
        String assignees = assignments.stream()
                .map(assignment -> "{\"userId\":\"" + assignment.userId()
                        + "\",\"allocationPercent\":" + assignment.allocationPercent() + "}")
                .collect(Collectors.joining(","));
        return """
                {
                  "title": "작업 API 구현",
                  "description": "팀 작업 API를 구현합니다.",
                  "estimatedMinutes": 90,
                  "startAt":"2026-09-01T09:00:00","dueAt": "2026-10-01T18:00:00",
                  "assignees": [%s]}
                """.formatted(assignees, otherMember);
    }

    private RequestPostProcessor authenticated(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                userId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private record TeamFixture(Space space, TeamDetailResponse team, UUID leaderId, UUID memberId) {
    }

    private record Assignment(UUID userId, int allocationPercent) {
    }
}
