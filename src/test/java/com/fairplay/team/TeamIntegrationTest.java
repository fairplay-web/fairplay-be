package com.fairplay.team;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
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
class TeamIntegrationTest extends PostgresIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired AuthService auth;
    @Autowired SpaceService spaceService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;

    @BeforeEach
    void resetDatabase() {
        jdbc.update("DELETE FROM team_memberships");
        jdbc.update("DELETE FROM teams");
        jdbc.update("DELETE FROM space_join_codes");
        jdbc.update("DELETE FROM space_memberships");
        jdbc.update("DELETE FROM spaces");
        jdbc.update("DELETE FROM spring_session");
        users.deleteAll();
    }

    @Test
    void teamApisRequireAnAuthenticatedSession() throws Exception {
        mvc.perform(post("/api/spaces/1/teams").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"테스트 팀\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void spaceMemberCanCreateApplyApproveAndAssignDeputyWithoutUserIdHeader() throws Exception {
        UUID leaderId = createUser("leader");
        UUID applicantId = createUser("applicant");
        Space space = createSpace(leaderId);
        spaceMembershipRepository.save(new SpaceMembership(
                space.getId(), applicantId, SpaceMemberRole.USER
        ));

        long teamId = createTeam(leaderId, space.getId());
        long applicationId = apply(applicantId, teamId);

        mvc.perform(patch("/api/team-applications/{applicationId}", applicationId)
                        .with(authenticated(leaderId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));

        mvc.perform(patch("/api/teams/{teamId}/deputy", teamId)
                        .with(authenticated(leaderId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + applicantId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deputyId").value(applicantId.toString()));

        mvc.perform(get("/api/spaces/{spaceId}/teams", space.getId()).with(authenticated(applicantId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(teamId))
                .andExpect(jsonPath("$[0].leaderId").value(leaderId.toString()));

        assertThat(jdbc.queryForObject("SELECT deputy_id FROM teams WHERE id = ?", UUID.class, teamId))
                .isEqualTo(applicantId);
    }

    private UUID createUser(String subject) {
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private Space createSpace(UUID leaderId) {
        return spaceService.createSpace(
                leaderId,
                "캡스톤 스페이스",
                "설명",
                LocalDateTime.of(2026, 9, 1, 9, 0),
                LocalDateTime.of(2026, 12, 20, 18, 0),
                SpaceStatus.PRIVATE
        );
    }

    private long createTeam(UUID leaderId, long spaceId) throws Exception {
        String response = mvc.perform(post("/api/spaces/{spaceId}/teams", spaceId)
                        .with(authenticated(leaderId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"공정한 팀\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("id").asLong();
    }

    private long apply(UUID applicantId, long teamId) throws Exception {
        String response = mvc.perform(post("/api/teams/{teamId}/applications", teamId)
                        .with(authenticated(applicantId)).with(csrf()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode body = mapper.readTree(response);
        return body.get("id").asLong();
    }

    private RequestPostProcessor authenticated(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                userId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
}
