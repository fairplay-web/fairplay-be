package com.fairplay.space;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.service.AuthService;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.support.PostgresIntegrationTest;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SpaceAuthenticationIntegrationTest extends PostgresIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired AuthService auth;

    @BeforeEach
    void resetDatabase() {
        jdbc.update("DELETE FROM space_join_codes");
        jdbc.update("DELETE FROM space_memberships");
        jdbc.update("DELETE FROM spaces");
        jdbc.update("DELETE FROM spring_session");
        users.deleteAll();
    }

    @Test
    void spaceApisRequireAnAuthenticatedSession() throws Exception {
        mvc.perform(post("/api/spaces").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(createSpaceRequest()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void authenticatedUserIdIsUsedWithoutXUserIdHeader() throws Exception {
        UUID managerId = createUser("manager");
        UUID memberId = createUser("member");

        long spaceId = createSpace(managerId);
        String code = issueJoinCode(managerId, spaceId);

        mvc.perform(post("/api/spaces/join").with(authenticated(memberId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/spaces").with(authenticated(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].spaceId").value(spaceId))
                .andExpect(jsonPath("$[0].role").value("USER"));

        assertThat(jdbc.queryForObject("SELECT manager_id FROM spaces WHERE id = ?", UUID.class, spaceId))
                .isEqualTo(managerId);
    }

    private UUID createUser(String subject) {
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private long createSpace(UUID managerId) throws Exception {
        String response = mvc.perform(post("/api/spaces").with(authenticated(managerId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(createSpaceRequest()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("id").asLong();
    }

    private String issueJoinCode(UUID managerId, long spaceId) throws Exception {
        String response = mvc.perform(post("/api/spaces/{spaceId}/join-code", spaceId)
                        .with(authenticated(managerId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expirationMinutes\":60}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode body = mapper.readTree(response);
        return body.get("code").asText();
    }

    private RequestPostProcessor authenticated(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                userId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private String createSpaceRequest() {
        return """
                {
                  "name": "캡스톤 프로젝트",
                  "description": "설명",
                  "startAt": "2026-09-01T09:00:00",
                  "endAt": "2026-12-20T18:00:00",
                  "status": "PRIVATE"
                }
                """;
    }
}
