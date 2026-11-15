package com.fairplay.common;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.dto.response.TeamDetailResponse;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ApiContractIntegrationTest extends PostgresIntegrationTest {
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;

    @Test
    void acceptsKoreanLocalTimeAndReturnsNulls() throws Exception {
        UUID user = user("manager");
        JsonNode response = createSpace(user, "2026-10-03T09:00:00", "2026-10-04T09:00:00");
        assertThat(response.get("startAt").asText()).isEqualTo("2026-10-03T09:00:00");
        assertThat(response.get("description").isNull()).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT start_at FROM spaces WHERE id = ?", LocalDateTime.class,
                response.get("id").asLong()).toInstant(ZoneOffset.ofHours(9))).isEqualTo(LocalDateTime.parse("2026-10-03T09:00:00").toInstant(ZoneOffset.ofHours(9)));
        assertThat(jdbcTemplate.queryForObject("SHOW TIME ZONE", String.class)).isEqualTo("Asia/Seoul");
    }

    @Test
    void rejectsOffsetBearingMalformedAndNumericDatesWithoutWritingData() throws Exception {
        UUID user = user("manager");
        for (String value : List.of("\"2026-10-03T09:00:00Z\"", "\"2026-10-03T09:00:00+09:00\"", "\"invalid-date\"", "123", "null")) {
            mockMvc.perform(post("/api/spaces").with(as(user)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"공간\",\"startAt\":" + value
                                    + ",\"endAt\":\"2026-10-04T09:00:00\"}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spaces", Long.class)).isZero();
    }

    @Test
    void rejectsInvalidPeriodsAndOversizedFieldsBeforeDatabaseWrite() throws Exception {
        UUID user = user("manager");
        for (String start : List.of("2026-10-03T09:00:00", "2026-10-03T10:00:00")) {
            mockMvc.perform(post("/api/spaces").with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(spaceBody("공간", start, "2026-10-03T09:00:00")))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(post("/api/spaces").with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(spaceBody("a".repeat(101), "2026-10-03T09:00:00", "2026-10-04T09:00:00")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spaces", Long.class)).isZero();
    }

    @Test
    void malformedIdentityAndInvalidPathIdsReturnCommonErrors() throws Exception {
        mockMvc.perform(get("/api/spaces").with(authentication(UsernamePasswordAuthenticationToken.authenticated(
                        "invalid-uuid", null, List.of(new SimpleGrantedAuthority("ROLE_USER"))))))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        UUID user = user("user");
        for (String id : List.of("0", "-1", "invalid", "9999999999999999999999999")) {
            mockMvc.perform(get("/api/spaces/" + id + "/join-code").with(as(user)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    @Test
    @DisplayName("관리자만 매번 새 코드를 발급하고 이전 코드는 참여에 사용할 수 없다")
    void onlyManagerIssuesFreshCodesAndPreviousCodeCannotJoin() throws Exception {
        UUID manager = user("manager");
        UUID member = user("member");
        Space space = space(manager);
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        mockMvc.perform(post("/api/spaces/" + space.getId() + "/join-code")
                        .with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expirationMinutes\":60}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        String previousCode = spaceService.createJoinCode(manager, space.getId(), 60L).getCode();
        mockMvc.perform(post("/api/spaces/" + space.getId() + "/join-code").with(as(manager)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expirationMinutes\":60}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(not(previousCode)));
        join(user("new-member"), previousCode, 400, "INVALID_JOIN_CODE");
        mockMvc.perform(post("/api/spaces/999999/join-code").with(as(manager)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expirationMinutes\":60}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
    }

    @Test
    void joiningReturnsInvalidExpiredAndDuplicateContracts() throws Exception {
        UUID manager = user("manager");
        UUID member = user("member");
        Space space = space(manager);
        String code = spaceService.createJoinCode(manager, space.getId(), 60L).getCode();
        join(member, "00000000", 400, "INVALID_JOIN_CODE");
        mockMvc.perform(post("/api/spaces/join").with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk());
        join(member, code, 409, "ALREADY_SPACE_MEMBER");
        jdbcTemplate.update("UPDATE space_join_codes SET expires_at = ? WHERE space_id = ?",
                LocalDateTime.now(ZoneOffset.ofHours(9)).minusMinutes(1), space.getId());
        join(user("other"), code, 409, "JOIN_CODE_EXPIRED");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM space_memberships", Long.class)).isEqualTo(2);
    }

    @Test
    void spaceManagerReadsTasksButOnlyApprovedLeaderCanDecideApplications() throws Exception {
        UUID manager = user("manager");
        UUID leader = user("leader");
        UUID applicant = user("applicant");
        Space space = space(manager);
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), leader, SpaceMemberRole.USER));
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), applicant, SpaceMemberRole.USER));
        TeamDetailResponse team = teamService.createTeam(leader, space.getId(), "팀");
        long application = teamApplicationService.apply(applicant, team.id()).getId();
        mockMvc.perform(get("/api/teams/" + team.id() + "/tasks").with(as(manager)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(get("/api/teams/" + team.id() + "/tasks").with(as(applicant)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        for (UUID user : List.of(manager, applicant)) {
            mockMvc.perform(patch("/api/team-applications/" + application).with(as(user)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        mockMvc.perform(patch("/api/team-applications/" + application).with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"REJECTED\"}"))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/teams/" + team.id() + "/tasks").with(as(applicant)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void teamMissingInvalidAndConflictErrorsUseDocumentedCodes() throws Exception {
        UUID leader = user("leader");
        UUID applicant = user("applicant");
        Space space = space(leader);
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), applicant, SpaceMemberRole.USER));
        TeamDetailResponse team = teamService.createTeam(leader, space.getId(), "팀");
        long application = teamApplicationService.apply(applicant, team.id()).getId();
        mockMvc.perform(post("/api/teams/999999/applications").with(as(applicant)).with(csrf()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mockMvc.perform(post("/api/teams/" + team.id() + "/applications").with(as(applicant)).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_CONFLICT"));
        mockMvc.perform(post("/api/spaces/" + space.getId() + "/teams").with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"새 팀\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_TEAM_MEMBER"));
        mockMvc.perform(patch("/api/team-applications/999999").with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("APPLICATION_NOT_FOUND"));
        mockMvc.perform(patch("/api/team-applications/" + application).with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"PENDING\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        teamApplicationService.decideApplication(leader, application, TeamMembershipStatus.REJECTED);
        mockMvc.perform(patch("/api/team-applications/" + application).with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_ALREADY_DECIDED"));
    }

    private void join(UUID user, String code, int status, String error) throws Exception {
        mockMvc.perform(post("/api/spaces/join").with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().is(status)).andExpect(jsonPath("$.code").value(error));
    }

    private JsonNode createSpace(UUID user, String start, String end) throws Exception {
        String response = mockMvc.perform(post("/api/spaces").with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(spaceBody("공간", start, end))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response);
    }

    private String spaceBody(String name, String start, String end) {
        return "{\"name\":\"" + name + "\",\"description\":null,\"startAt\":\"" + start
                + "\",\"endAt\":\"" + end + "\"}";
    }

    private UUID user(String subject) {
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private Space space(UUID manager) {
        Space space = spaceService.createSpace(manager, "공간", null, LocalDateTime.parse("2026-10-03T09:00:00"),
                LocalDateTime.parse("2026-10-04T09:00:00"));
        spaceService.updateTeamBuildingPeriod(manager, space.getId(), LocalDateTime.now(ZoneOffset.ofHours(9)).minusDays(1),
                LocalDateTime.now(ZoneOffset.ofHours(9)).plusDays(1), 0L);
        return space;
    }

    private RequestPostProcessor as(UUID user) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                user.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
}
