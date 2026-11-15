package com.fairplay.team;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.service.AuthService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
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

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoSpyBean UserRepository userRepository;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;

    @Test
    void teamApisRequireAnAuthenticatedSession() throws Exception {
        mockMvc.perform(post("/api/spaces/1/teams").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"테스트 팀\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void spaceMemberCanCreateAndJoinWithoutUserIdHeader() throws Exception {
        UUID leaderId = createUser("leader");
        UUID applicantId = createUser("applicant");
        Space space = createSpace(leaderId);
        spaceMembershipRepository.save(new SpaceMembership(
                space.getId(), applicantId, SpaceMemberRole.USER
        ));

        long teamId = createTeam(leaderId, space.getId());
        long applicationId = apply(applicantId, teamId);

        mockMvc.perform(patch("/api/team-applications/{applicationId}", applicationId)
                        .with(authenticated(leaderId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));


        mockMvc.perform(get("/api/spaces/{spaceId}/teams", space.getId()).with(authenticated(applicantId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(teamId))
                .andExpect(jsonPath("$[0].leaderId").value(leaderId.toString()));

    }

    @Test
    @DisplayName("응답의 신청자 이름 조회가 실패해도 신청과 승인 결과는 커밋된다")
    void applicationAndApprovalStayCommittedWhenResponseLookupFails() throws Exception {
        // given
        UUID leaderId = createUser("leader");
        UUID applicantId = createUser("applicant");
        Space space = createSpace(leaderId);
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), applicantId, SpaceMemberRole.USER));
        long teamId = createTeam(leaderId, space.getId());
        doReturn(Optional.empty()).when(userRepository).findById(applicantId);

        // when
        assertThatThrownBy(() -> mockMvc.perform(post("/api/teams/{teamId}/applications", teamId)
                        .with(authenticated(applicantId)).with(csrf())))
                .hasRootCauseInstanceOf(NoSuchElementException.class);

        // then
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM team_memberships WHERE team_id=? AND user_id=?",
                String.class, teamId, applicantId)).isEqualTo("PENDING");
        long applicationId = jdbcTemplate.queryForObject(
                "SELECT id FROM team_memberships WHERE team_id=? AND user_id=?",
                Long.class, teamId, applicantId);

        // when
        assertThatThrownBy(() -> mockMvc.perform(patch("/api/team-applications/{applicationId}", applicationId)
                        .with(authenticated(leaderId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}")))
                .hasRootCauseInstanceOf(NoSuchElementException.class);

        // then
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM team_memberships WHERE id=?", String.class, applicationId)).isEqualTo("APPROVED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM activity_logs WHERE action='TEAM_APPLICATION_DECIDED' AND target_id=?",
                Long.class, applicationId)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM personal_notification_outbox WHERE type='TEAM_APPLICATION_APPROVED' AND target_id=?",
                Long.class, applicationId)).isEqualTo(1L);
    }

    private UUID createUser(String subject) {
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private Space createSpace(UUID leaderId) {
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
        return space;
    }

    private long createTeam(UUID leaderId, long spaceId) throws Exception {
        String response = mockMvc.perform(post("/api/spaces/{spaceId}/teams", spaceId)
                        .with(authenticated(leaderId)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"공정한 팀\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response).get("id").asLong();
    }

    private long apply(UUID applicantId, long teamId) throws Exception {
        String response = mockMvc.perform(post("/api/teams/{teamId}/applications", teamId)
                        .with(authenticated(applicantId)).with(csrf()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode body = jsonMapper.readTree(response);
        return body.get("id").asLong();
    }

    private RequestPostProcessor authenticated(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                userId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
}
