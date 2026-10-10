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
import com.fairplay.team.service.TeamService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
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
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ApiContractIntegrationTest extends PostgresIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired SpaceMembershipRepository memberships;

    @Test
    void acceptsOffsetsPersistsSameInstantAndReturnsUtcWithNulls() throws Exception {
        UUID user = user("manager");
        JsonNode response = createSpace(user, "2026-10-03T09:00:00+09:00", "2026-10-04T00:00:00Z");
        assertThat(response.get("startAt").asText()).isEqualTo("2026-10-03T00:00:00Z");
        assertThat(response.get("description").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT start_at FROM spaces WHERE id = ?", OffsetDateTime.class,
                response.get("id").asLong()).toInstant()).isEqualTo(OffsetDateTime.parse("2026-10-03T00:00:00Z").toInstant());
        assertThat(jdbc.queryForObject("SHOW TIME ZONE", String.class)).isEqualTo("UTC");
    }

    @Test
    void rejectsOffsetlessMalformedAndNumericDatesWithoutWritingData() throws Exception {
        UUID user = user("manager");
        for (String value : List.of("\"2026-10-03T09:00:00\"", "\"invalid-date\"", "123", "null")) {
            mvc.perform(post("/api/spaces").with(as(user)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"공간\",\"startAt\":" + value
                                    + ",\"endAt\":\"2026-10-04T00:00:00Z\"}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM spaces", Long.class)).isZero();
    }

    @Test
    void rejectsInvalidPeriodsAndOversizedFieldsBeforeDatabaseWrite() throws Exception {
        UUID user = user("manager");
        for (String start : List.of("2026-10-03T09:00:00+09:00", "2026-10-03T10:00:00+09:00")) {
            mvc.perform(post("/api/spaces").with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(spaceBody("공간", start, "2026-10-03T00:00:00Z")))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(post("/api/spaces").with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(spaceBody("a".repeat(101), "2026-10-03T00:00:00Z", "2026-10-04T00:00:00Z")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM spaces", Long.class)).isZero();
    }

    @Test
    void malformedIdentityAndInvalidPathIdsReturnCommonErrors() throws Exception {
        mvc.perform(get("/api/spaces").with(authentication(UsernamePasswordAuthenticationToken.authenticated(
                        "invalid-uuid", null, List.of(new SimpleGrantedAuthority("ROLE_USER"))))))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        UUID user = user("user");
        for (String id : List.of("0", "-1", "invalid", "9999999999999999999999999")) {
            mvc.perform(get("/api/spaces/" + id + "/join-code").with(as(user)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    @Test
    @DisplayName("관리자만 매번 새 코드를 발급하고 이전 코드는 참여에 사용할 수 없다")
    void onlyManagerIssuesFreshCodesAndPreviousCodeCannotJoin() throws Exception {
        UUID manager = user("manager");
        UUID member = user("member");
        Space space = space(manager);
        memberships.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        mvc.perform(post("/api/spaces/" + space.getId() + "/join-code")
                        .with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expirationMinutes\":60}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        String previousCode = spaces.createJoinCode(manager, space.getId(), 60L).getCode();
        mvc.perform(post("/api/spaces/" + space.getId() + "/join-code").with(as(manager)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expirationMinutes\":60}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(not(previousCode)));
        join(user("new-member"), previousCode, 400, "INVALID_JOIN_CODE");
        mvc.perform(post("/api/spaces/999999/join-code").with(as(manager)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expirationMinutes\":60}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
    }

    @Test
    void joiningReturnsInvalidExpiredAndDuplicateContracts() throws Exception {
        UUID manager = user("manager");
        UUID member = user("member");
        Space space = space(manager);
        String code = spaces.createJoinCode(manager, space.getId(), 60L).getCode();
        join(member, "00000000", 400, "INVALID_JOIN_CODE");
        mvc.perform(post("/api/spaces/join").with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk());
        join(member, code, 409, "ALREADY_SPACE_MEMBER");
        jdbc.update("UPDATE space_join_codes SET expires_at = ? WHERE space_id = ?",
                OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1), space.getId());
        join(user("other"), code, 409, "JOIN_CODE_EXPIRED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM space_memberships", Long.class)).isEqualTo(2);
    }

    @Test
    void spaceManagerDoesNotGainTeamPermissionsAndOnlyApprovedLeaderCanDecide() throws Exception {
        UUID manager = user("manager");
        UUID leader = user("leader");
        UUID applicant = user("applicant");
        Space space = space(manager);
        memberships.save(new SpaceMembership(space.getId(), leader, SpaceMemberRole.USER));
        memberships.save(new SpaceMembership(space.getId(), applicant, SpaceMemberRole.USER));
        TeamDetailResponse team = teams.createTeam(leader, space.getId(), "팀");
        long application = teams.apply(applicant, team.id()).getId();
        for (UUID user : List.of(manager, applicant)) {
            mvc.perform(get("/api/teams/" + team.id() + "/tasks").with(as(user)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            mvc.perform(patch("/api/team-applications/" + application).with(as(user)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            mvc.perform(patch("/api/teams/" + team.id() + "/deputy").with(as(user)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + applicant + "\"}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        teams.decideApplication(leader, application, TeamMembershipStatus.REJECTED);
        mvc.perform(get("/api/teams/" + team.id() + "/tasks").with(as(applicant)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void teamMissingInvalidAndConflictErrorsUseDocumentedCodes() throws Exception {
        UUID leader = user("leader");
        UUID applicant = user("applicant");
        Space space = space(leader);
        memberships.save(new SpaceMembership(space.getId(), applicant, SpaceMemberRole.USER));
        TeamDetailResponse team = teams.createTeam(leader, space.getId(), "팀");
        long application = teams.apply(applicant, team.id()).getId();
        mvc.perform(post("/api/teams/999999/applications").with(as(applicant)).with(csrf()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mvc.perform(post("/api/teams/" + team.id() + "/applications").with(as(applicant)).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_CONFLICT"));
        mvc.perform(post("/api/spaces/" + space.getId() + "/teams").with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"새 팀\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_TEAM_MEMBER"));
        mvc.perform(patch("/api/team-applications/999999").with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("APPLICATION_NOT_FOUND"));
        mvc.perform(patch("/api/team-applications/" + application).with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"PENDING\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(patch("/api/teams/" + team.id() + "/deputy").with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + applicant + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_DEPUTY"));
        teams.decideApplication(leader, application, TeamMembershipStatus.REJECTED);
        mvc.perform(patch("/api/team-applications/" + application).with(as(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_ALREADY_DECIDED"));
    }

    private void join(UUID user, String code, int status, String error) throws Exception {
        mvc.perform(post("/api/spaces/join").with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().is(status)).andExpect(jsonPath("$.code").value(error));
    }

    private JsonNode createSpace(UUID user, String start, String end) throws Exception {
        String response = mvc.perform(post("/api/spaces").with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(spaceBody("공간", start, end))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(response);
    }

    private String spaceBody(String name, String start, String end) {
        return "{\"name\":\"" + name + "\",\"description\":null,\"startAt\":\"" + start
                + "\",\"endAt\":\"" + end + "\"}";
    }

    private UUID user(String subject) {
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private Space space(UUID manager) {
        Space space = spaces.createSpace(manager, "공간", null, OffsetDateTime.parse("2026-10-03T00:00:00Z"),
                OffsetDateTime.parse("2026-10-04T00:00:00Z"));
        spaces.updateTeamBuildingPeriod(manager, space.getId(), OffsetDateTime.now(ZoneOffset.UTC).minusDays(1),
                OffsetDateTime.now(ZoneOffset.UTC).plusDays(1), 0L);
        return space;
    }

    private RequestPostProcessor as(UUID user) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                user.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
}
