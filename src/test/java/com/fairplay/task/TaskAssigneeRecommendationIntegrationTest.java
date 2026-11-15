package com.fairplay.task;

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
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TaskAssigneeRecommendationIntegrationTest extends PostgresIntegrationTest {
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired Clock clock;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired TaskAssignmentRepository taskAssignmentRepository;
    private UUID manager;
    private List<UUID> members;
    private Long spaceId;
    private Long teamId;

    @BeforeEach void prepareTeam() {
        manager = user("관리자");
        LocalDateTime now = LocalDateTime.now(clock);
        var space = spaceService.createSpace(manager, "추천 계약", null, now.minusDays(1), now.plusDays(60));
        spaceId = space.getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, now.minusDays(1), now.plusDays(1), space.getVersion());
        members = new ArrayList<>();
        for (String name : List.of("가", "나", "다", "라", "마")) {
            UUID member = user(name);
            members.add(member);
            spaceMembershipRepository.save(new SpaceMembership(spaceId, member, SpaceMemberRole.USER));
        }
        teamId = teamService.createTeam(members.getFirst(), spaceId, "추천 팀").id();
        for (UUID member : members.subList(1, members.size())) {
            teamMembershipRepository.save(new TeamMembership(teamId, spaceId, member, TeamMembershipStatus.APPROVED));
        }
    }

    @Test @DisplayName("모든 상태의 예상 작업량과 배분을 합산하고 무담당 팀원부터 요청 인원·균등 배분만 반환한다")
    void recommendsByCurrentWeightedAllocationsAcrossAllStates() throws Exception {
        task(teamId, 8, "DONE", Map.of(members.get(0), 50, members.get(1), 50));
        task(teamId, 3, "TODO", Map.of(members.get(1), 100));
        task(teamId, 5, "IN_PROGRESS", Map.of(members.get(2), 60, members.get(3), 40));
        task(teamId, 1, "REVISING", Map.of(members.get(3), 100));

        JsonNode result = read(recommend(members.get(1), "3").andExpect(status().isOk()));

        assertThat(ids(result)).containsExactly(members.get(4), members.get(2), members.get(3));
        assertThat(result).extracting(row -> row.get("allocationPercent").asInt()).containsExactly(34, 33, 33);
        assertThat(result).allSatisfy(row -> assertThat(row.properties()).extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("userId", "allocationPercent"));
        JsonNode everyone = read(recommend(members.getFirst(), "5").andExpect(status().isOk()));
        assertThat(ids(everyone)).containsExactly(members.get(4), members.get(2), members.get(3), members.get(0), members.get(1));
        assertThat(everyone).allSatisfy(row -> assertThat(row.get("allocationPercent").asInt()).isEqualTo(20));
    }

    @Test @DisplayName("다른 팀의 작업·대기·거절·탈퇴한 팀원을 제외하고 현재 배분과 삭제를 반영한다")
    void isolatesTeamsAndRecalculatesCurrentAssignments() throws Exception {
        long owned = task(teamId, 8, "TODO", Map.of(members.get(0), 100));
        var otherTeam = teamService.createTeam(manager, spaceId, "다른 팀");
        task(otherTeam.id(), 8, "TODO", Map.of(members.get(1), 100));
        teamMembershipRepository.save(new TeamMembership(teamId, spaceId, user("0대기"), TeamMembershipStatus.PENDING));
        teamMembershipRepository.save(new TeamMembership(teamId, spaceId, user("0거절"), TeamMembershipStatus.REJECTED));
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?", teamId, members.get(2));
        assertThat(ids(read(recommend(members.get(1), "4").andExpect(status().isOk()))))
                .containsExactly(members.get(1), members.get(3), members.get(4), members.get(0));

        jdbcTemplate.update("UPDATE task_assignments SET user_id=? WHERE task_id=?", members.get(1), owned);
        assertThat(ids(read(recommend(members.get(0), "1").andExpect(status().isOk())))).containsExactly(members.get(0));
        taskRepository.deleteById(owned);
        assertThat(ids(read(recommend(members.get(0), "4").andExpect(status().isOk()))))
                .containsExactly(members.get(0), members.get(1), members.get(3), members.get(4));
    }

    @Test @DisplayName("작업이 없거나 작업량·이름이 같으면 이름과 사용자 ID 순으로 안정적으로 선택한다")
    void breaksTiesByNameThenUserId() throws Exception {
        jdbcTemplate.update("UPDATE users SET name='같은 이름' WHERE id=? OR id=?", members.get(0), members.get(1));
        List<UUID> sameNames = members.subList(0, 2).stream().sorted(Comparator.comparing(UUID::toString)).toList();
        List<UUID> expected = new ArrayList<>(sameNames);
        expected.addAll(members.subList(2, 5));
        assertThat(ids(read(recommend(members.get(1), "5").andExpect(status().isOk())))).containsExactlyElementsOf(expected);
    }

    @ParameterizedTest @ValueSource(strings = {"0", "-1", "6", "100", "101", "2.5", "invalid"})
    @DisplayName("추천 인원은 승인 팀원 수 이하이며1~100 정수여야 한다")
    void rejectsInvalidRequestedCount(String count) throws Exception {
        recommend(members.getFirst(), count).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test @DisplayName("인원 누락·없는 팀·미인증·비팀원·관리자 단독 권한을 검사한다")
    void enforcesRequestAndMembershipBoundaries() throws Exception {
        mockMvc.perform(get(endpoint()).with(as(members.getFirst()))).andExpect(status().isBadRequest());
        mockMvc.perform(get(endpoint()).param("count", "1")).andExpect(status().isUnauthorized());
        for (UUID outsider : List.of(manager, user("외부"))) {
            recommend(outsider, "1").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        mockMvc.perform(get("/api/teams/{id}/task-assignee-recommendations", Long.MAX_VALUE)
                        .with(as(members.getFirst())).param("count", "1"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
    }

    @Test @DisplayName("1인 팀은 추천하지 않으며 팀빌딩 기간 종료는 기존 팀의 작업 추천을 막지 않는다")
    void followsMinimumMembersWithoutRestrictingTeamBuildingPeriod() throws Exception {
        LocalDateTime now = LocalDateTime.now(clock);
        jdbcTemplate.update("UPDATE spaces SET team_building_opens_at=?,team_building_closes_at=? WHERE id=?",
                now.minusDays(2), now.minusDays(1), spaceId);
        recommend(members.getFirst(), "1").andExpect(status().isOk());
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id<>?", teamId, members.getFirst());
        recommend(members.getFirst(), "1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
    }

    @Test @DisplayName("FINAL 마감 이후와 유효 팀 삭제 동의 중에는 새 작업 담당자를 추천하지 않는다")
    void followsWorkClosureAndDeletionFreeze() throws Exception {
        teamDeletionService.createDeletionRequest(members.getFirst(), teamId);
        recommend(members.getFirst(), "2").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TEAM_DELETION_IN_PROGRESS"));
        jdbcTemplate.update("DELETE FROM team_deletion_requests WHERE team_id=?", teamId);
        LocalDateTime now = LocalDateTime.now(clock);
        jdbcTemplate.update("INSERT INTO evaluation_rounds(space_id,type,status,opens_at,closes_at) VALUES (?,'FINAL','OPEN',?,?)",
                spaceId, now.minusDays(2), now.minusDays(1));
        recommend(members.getFirst(), "2").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_WORK_CLOSED"));
    }

    @Test @DisplayName("추천은 저장·예약하지 않고 사용자가 조정한 담당 배분을 기존 생성 API로 저장한다")
    void remainsReadOnlyAndAllowsManualSelectionBeforeCreation() throws Exception {
        assertThat(read(recommend(members.getFirst(), "1").andExpect(status().isOk())))
                .isEqualTo(read(recommend(members.getFirst(), "1").andExpect(status().isOk())));
        assertThat(taskRepository.count()).isZero();
        assertThat(taskAssignmentRepository.count()).isZero();
        String body = jsonMapper.writeValueAsString(Map.of("title", "추천 후 직접 조정", "description", "설명", "estimatedMinutes", 90,
                "startAt", LocalDateTime.now(clock).plusDays(1), "dueAt", LocalDateTime.now(clock).plusDays(2),
                "assignees", List.of(Map.of("userId", members.get(1), "allocationPercent", 100))));
        mockMvc.perform(post("/api/teams/{id}/tasks", teamId).with(as(members.getFirst())).with(csrf())
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.assignees[0].userId").value(members.get(1).toString()));
        assertThat(ids(read(recommend(members.getFirst(), "1").andExpect(status().isOk())))).containsExactly(members.getFirst());
    }

    private long task(Long targetTeamId, int weight, String status, Map<UUID, Integer> allocation) {
        LocalDateTime now = LocalDateTime.now(clock);
        Task task = taskRepository.saveAndFlush(new Task(targetTeamId, "작업량 자료", "내용", weight, now, now.plusDays(3), now));
        taskAssignmentRepository.saveAllAndFlush(allocation.entrySet().stream().map(entry -> new TaskAssignment(task.getId(), entry.getKey(), entry.getValue())).toList());
        jdbcTemplate.update("UPDATE tasks SET status=?,completed_at=? WHERE id=?", status, status.equals("DONE") ? now : null, task.getId());
        return task.getId();
    }
    private ResultActions recommend(UUID userId, String count) throws Exception {
        return mockMvc.perform(get(endpoint()).with(as(userId)).param("count", count));
    }
    private String endpoint() { return "/api/teams/" + teamId + "/task-assignee-recommendations"; }
    private JsonNode read(ResultActions action) throws Exception { return jsonMapper.readTree(action.andReturn().getResponse().getContentAsByteArray()); }
    private List<UUID> ids(JsonNode result) {
        List<UUID> ids = new ArrayList<>();
        result.forEach(row -> ids.add(UUID.fromString(row.get("userId").asText())));
        return ids;
    }
    private RequestPostProcessor as(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId.toString(), null, List.of()));
    }
    private UUID user(String name) {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", name)).id();
    }
}
