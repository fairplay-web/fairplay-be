package com.fairplay.team;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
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
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TeamDeletionIntegrationTest extends PostgresIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired SpaceMembershipRepository spaceMemberships;

    @Test
    void approvedMembersMustExplicitlyConsentBeforeLeaderDeletesTeam() throws Exception {
        UUID leader = createUser("deletion-leader");
        UUID member = createUser("deletion-member");
        Space space = createSpace(leader);
        spaceMemberships.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        long teamId = createTeam(leader, space.getId());
        approve(leader, member, teamId);

        JsonNode created = mapper.readTree(mvc.perform(post("/api/teams/{teamId}/deletion-requests", teamId)
                        .with(authenticated(leader)).with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.members.length()").value(2))
                .andExpect(jsonPath("$.members[*].decision").value(everyItem(is("UNANSWERED"))))
                .andReturn().getResponse().getContentAsString());
        assertThat(created.properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                "id", "teamId", "status", "version", "requestedBy", "requestedAt", "canDelete",
                "taskCount", "deliverableCount", "members", "workFrozen");
        long requestId = created.get("id").asLong();

        mvc.perform(get("/api/teams/{teamId}/deletion-request", teamId).with(authenticated(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(requestId))
                .andExpect(jsonPath("$.members[*].decision").value(everyItem(is("UNANSWERED"))));

        mvc.perform(put("/api/team-deletion-requests/{requestId}/consent", requestId)
                        .with(authenticated(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agree\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));

        JsonNode ready = mapper.readTree(mvc.perform(put("/api/team-deletion-requests/{requestId}/consent", requestId)
                        .with(authenticated(leader)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agree\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.canDelete").value(true))
                .andReturn().getResponse().getContentAsString());

        mvc.perform(delete("/api/teams/{teamId}", teamId)
                        .param("deletionRequestId", Long.toString(requestId))
                        .param("expectedVersion", ready.get("version").asText())
                        .with(authenticated(leader)).with(csrf()))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams WHERE id=?", Integer.class, teamId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM team_deletion_requests WHERE id=?", Integer.class, requestId)).isZero();
    }

    @Test
    void leaderCanLeaveOnlyByNamingCurrentApprovedSuccessor() throws Exception {
        UUID leader = createUser("leaving-leader");
        UUID successor = createUser("leaving-successor");
        Space space = createSpace(leader);
        spaceMemberships.save(new SpaceMembership(space.getId(), successor, SpaceMemberRole.USER));
        long teamId = createTeam(leader, space.getId());
        approve(leader, successor, teamId);

        mvc.perform(delete("/api/teams/{teamId}/members/me", teamId)
                        .with(authenticated(leader)).with(csrf()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_NEXT_LEADER"));

        mvc.perform(delete("/api/teams/{teamId}/members/me", teamId)
                        .param("nextLeaderId", successor.toString())
                        .with(authenticated(leader)).with(csrf()))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT leader_id FROM teams WHERE id=?", UUID.class, teamId)).isEqualTo(successor);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM team_memberships WHERE team_id=? AND user_id=?", Integer.class,
                teamId, leader)).isZero();
    }

    private UUID createUser(String subject) {
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", subject)).id();
    }

    private Space createSpace(UUID manager) {
        Space space = spaces.createSpace(manager, "삭제 테스트", "설명",
                OffsetDateTime.of(2026, 9, 1, 9, 0, 0, 0, ZoneOffset.ofHours(9)),
                OffsetDateTime.of(2026, 12, 20, 18, 0, 0, 0, ZoneOffset.ofHours(9)));
        spaces.updateTeamBuildingPeriod(manager, space.getId(), OffsetDateTime.now(ZoneOffset.UTC).minusDays(1),
                OffsetDateTime.now(ZoneOffset.UTC).plusDays(1), 0L);
        return space;
    }

    private long createTeam(UUID leader, long spaceId) throws Exception {
        String body = mvc.perform(post("/api/spaces/{spaceId}/teams", spaceId).with(authenticated(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"삭제 팀\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("id").asLong();
    }

    private void approve(UUID leader, UUID applicant, long teamId) throws Exception {
        String body = mvc.perform(post("/api/teams/{teamId}/applications", teamId).with(authenticated(applicant)).with(csrf()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/team-applications/{applicationId}",
                        mapper.readTree(body).get("id").asLong()).with(authenticated(leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isOk());
    }

    private RequestPostProcessor authenticated(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
}
