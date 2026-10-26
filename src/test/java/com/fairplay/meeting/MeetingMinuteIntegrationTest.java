package com.fairplay.meeting;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.dashboard.service.ManagerDashboardMemberService;
import com.fairplay.meeting.dto.CreateMeetingMinuteRequest;
import com.fairplay.meeting.dto.MeetingMinuteResponse;
import com.fairplay.meeting.dto.UpdateMeetingMinuteRequest;
import com.fairplay.meeting.service.MeetingMinuteService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamLeaveService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class MeetingMinuteIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-27T03:00:00Z");
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired TeamMembershipRepository teamMembers;
    @Autowired MeetingMinuteService minutes;
    @Autowired TeamLeaveService leaves;
    @Autowired TeamDeletionService deletions;
    @Autowired ManagerDashboardMemberService participants;
    @MockitoBean Clock clock;
    UUID manager, leader, member, colleague, pending, rejected, outsider;
    Long spaceId, teamId, otherTeamId;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        manager = user("관리자"); leader = user("리더"); member = user("팀원"); colleague = user("동료");
        pending = user("대기"); rejected = user("거절"); outsider = user("다른 팀");
        spaceId = spaces.createSpace(manager, "회의록 공간", null, now().minusDays(1), now().plusDays(30)).getId();
        spaces.updateTeamBuildingPeriod(manager, spaceId, now().minusDays(1), now().plusDays(1), 0L);
        for (UUID user : List.of(leader, member, colleague, pending, rejected, outsider)) {
            spaceMembers.save(new SpaceMembership(spaceId, user, SpaceMemberRole.USER));
        }
        teamId = teams.createTeam(leader, spaceId, "회의 팀").id();
        for (UUID user : List.of(member, colleague)) addMember(user, TeamMembershipStatus.APPROVED);
        addMember(pending, TeamMembershipStatus.PENDING);
        addMember(rejected, TeamMembershipStatus.REJECTED);
        otherTeamId = teams.createTeam(outsider, spaceId, "다른 팀").id();
    }

    @Test @DisplayName("팀 회의록 등록·목록·상세·부분 수정·삭제 API는 명세의 DTO와 최초 작성자를 유지한다")
    void fullCrudContract() throws Exception {
        JsonNode created = json.readTree(mvc.perform(post(collection()).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"title":"  팀 회의  ","meetingAt":"2026-10-27T19:00:00"}
                                """))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        long id = created.get("id").asLong();
        assertThat(created.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                "id", "teamId", "authorId", "authorName", "title", "meetingAt", "agenda", "content", "decisions",
                "attendees", "version", "createdAt", "updatedAt");
        assertThat(created.get("authorId").asText()).isEqualTo(member.toString());
        assertThat(created.get("authorName").asText()).isEqualTo("팀원");
        assertThat(created.get("title").asText()).isEqualTo("팀 회의");
        for (String field : List.of("agenda", "content", "decisions")) assertThat(created.get(field).asText()).isEmpty();
        assertThat(created.get("attendees")).isEmpty();
        assertThat(created.get("version").asLong()).isZero();
        assertThat(created.get("meetingAt").asText()).isEqualTo("2026-10-27T19:00:00");
        mvc.perform(get(path(id)).with(as(colleague))).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value(""));
        JsonNode listed = list();
        assertThat(listed).hasSize(1);
        assertThat(listed.get(0).properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                "id", "teamId", "authorId", "authorName", "title", "meetingAt", "attendeeCount", "version", "createdAt", "updatedAt");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        mvc.perform(patch(path(id)).with(as(colleague)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("expectedVersion", 0, "title", "공동 편집", "content", "# 논의 원문",
                                "agenda", "안건", "decisions", "합의", "attendeeIds", List.of(member, leader)))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.authorId").value(member.toString()))
                .andExpect(jsonPath("$.createdAt").value(created.get("createdAt").asText()))
                .andExpect(jsonPath("$.updatedAt").value("2026-10-27T12:01:00"));
        assertThat(list().get(0).get("attendeeCount").asInt()).isEqualTo(2);
        mvc.perform(delete(path(id)).with(as(leader)).with(csrf()).param("expectedVersion", "1"))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(get(path(id)).with(as(member))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEETING_MINUTE_NOT_FOUND"));
        assertThat(list()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM meeting_minute_attendees", Integer.class)).isZero();
    }

    @Test @DisplayName("참석자는 UUID 순서와 현재 표시명으로 반환하고 이름 변경만으로 회의록 버전을 바꾸지 않는다")
    void returnsCurrentNamesAndStableAttendanceOrder() {
        var minute = create(member, List.of(colleague, leader));
        jdbc.update("UPDATE users SET name='이름 변경' WHERE id=?", member);
        jdbc.update("UPDATE users SET name='참석자 이름 변경' WHERE id=?", colleague);
        var detail = minutes.get(leader, minute.id());
        assertThat(detail.authorName()).isEqualTo("이름 변경");
        assertThat(detail.attendees()).extracting(attendee -> attendee.userId().toString()).isSorted();
        assertThat(detail.attendees()).filteredOn(attendee -> attendee.userId().equals(colleague)).singleElement()
                .satisfies(attendee -> assertThat(attendee.name()).isEqualTo("참석자 이름 변경"));
        assertThat(detail.version()).isZero();
        assertThat(detail.updatedAt()).isEqualTo(minute.updatedAt());
    }

    @Test @DisplayName("버전만 또는 알 수 없는 필드만 보낸 수정은 거절하고 위조 소속·작성자는 사용하지 않는다")
    void ignoresUnknownFieldsWithoutChangingIdentity() throws Exception {
        var minute = create(member, List.of());
        for (String body : List.of("{\"expectedVersion\":0}", "{\"expectedVersion\":0,\"unknown\":true}")) {
            mvc.perform(patch(path(minute.id())).with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(patch(path(minute.id())).with(as(colleague)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("expectedVersion", 0, "title", "안전한 편집",
                                "authorId", colleague, "teamId", otherTeamId, "id", 99999, "userId", manager))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authorId").value(member.toString()))
                .andExpect(jsonPath("$.teamId").value(teamId));
    }

    private MeetingMinuteResponse create(UUID author, List<UUID> attendees) {
        return minutes.create(author, teamId, createRequest(Map.of("title", "회의록", "meetingAt", "2026-10-27T19:00:00",
                "attendeeIds", attendees)));
    }

    private CreateMeetingMinuteRequest createRequest(Object body) {
        return json.readValue(json.writeValueAsString(body), CreateMeetingMinuteRequest.class);
    }

    private UpdateMeetingMinuteRequest updateRequest(Object body) {
        return json.readValue(json.writeValueAsString(body), UpdateMeetingMinuteRequest.class);
    }

    private JsonNode list() throws Exception {
        return json.readTree(mvc.perform(get(collection()).with(as(member))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private UUID user(String name) {
        String subject = UUID.randomUUID().toString();
        return auth.login(new GoogleIdentity(subject, subject + "@example.com", name)).id();
    }

    private void addMember(UUID user, TeamMembershipStatus status) {
        teamMembers.save(new TeamMembership(teamId, spaceId, user, status, now()));
    }

    private LocalDateTime now() { return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.ofHours(9)); }
    private String collection() { return "/api/teams/" + teamId + "/meeting-minutes"; }
    private String path(long id) { return "/api/meeting-minutes/" + id; }
    private RequestPostProcessor as(UUID user) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(user.toString(), null, List.of()));
    }
}
