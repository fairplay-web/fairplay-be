package com.fairplay.meeting;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.dashboard.service.ManagerDashboardMemberQueryService;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.meeting.dto.CreateMeetingMinuteRequest;
import com.fairplay.meeting.dto.MeetingMinuteResponse;
import com.fairplay.meeting.dto.UpdateMeetingMinuteRequest;
import com.fairplay.meeting.service.MeetingMinuteService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceMembershipRemovalService;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamLeaveService;
import com.fairplay.team.service.TeamLifecycleGuard;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired MeetingMinuteService meetingMinuteService;
    @Autowired TeamLeaveService teamLeaveService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired ManagerDashboardMemberQueryService managerDashboardMemberQueryService;
    @Autowired SpaceMembershipRemovalService spaceMembershipRemovalService;
    @Autowired TeamLifecycleGuard teamLifecycleGuard;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @MockitoBean Clock clock;
    UUID manager, leader, member, colleague, pending, rejected, outsider;
    Long spaceId, teamId, otherTeamId;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        manager = user("관리자"); leader = user("리더"); member = user("팀원"); colleague = user("동료");
        pending = user("대기"); rejected = user("거절"); outsider = user("다른 팀");
        spaceId = spaceService.createSpace(manager, "회의록 공간", null, now().minusDays(1), now().plusDays(30)).getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, now().minusDays(1), now().plusDays(1), 0L);
        for (UUID user : List.of(leader, member, colleague, pending, rejected, outsider)) {
            spaceMembershipRepository.save(new SpaceMembership(spaceId, user, SpaceMemberRole.USER));
        }
        teamId = teamService.createTeam(leader, spaceId, "회의 팀").id();
        for (UUID user : List.of(member, colleague)) addMember(user, TeamMembershipStatus.APPROVED);
        addMember(pending, TeamMembershipStatus.PENDING);
        addMember(rejected, TeamMembershipStatus.REJECTED);
        otherTeamId = teamService.createTeam(outsider, spaceId, "다른 팀").id();
    }

    @Test @DisplayName("팀 회의록 등록·목록·상세·부분 수정·삭제 API는 명세의 DTO와 최초 작성자를 유지한다")
    void fullCrudContract() throws Exception {
        JsonNode created = jsonMapper.readTree(mockMvc.perform(post(collection()).with(as(member)).with(csrf())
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
        mockMvc.perform(get(path(id)).with(as(colleague))).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value(""));
        JsonNode listed = list();
        assertThat(listed).hasSize(1);
        assertThat(listed.get(0).properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                "id", "teamId", "authorId", "authorName", "title", "meetingAt", "attendeeCount", "version", "createdAt", "updatedAt");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        mockMvc.perform(patch(path(id)).with(as(colleague)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("expectedVersion", 0, "title", "공동 편집", "content", "# 논의 원문",
                                "agenda", "안건", "decisions", "합의", "attendeeIds", List.of(member, leader)))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.authorId").value(member.toString()))
                .andExpect(jsonPath("$.createdAt").value(created.get("createdAt").asText()))
                .andExpect(jsonPath("$.updatedAt").value("2026-10-27T12:01:00"));
        assertThat(list().get(0).get("attendeeCount").asInt()).isEqualTo(2);
        mockMvc.perform(delete(path(id)).with(as(leader)).with(csrf()).param("expectedVersion", "1"))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        mockMvc.perform(get(path(id)).with(as(member))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEETING_MINUTE_NOT_FOUND"));
        assertThat(list()).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM meeting_minute_attendees", Integer.class)).isZero();
    }

    @Test @DisplayName("참석자는 UUID 순서와 현재 표시명으로 반환하고 이름 변경만으로 회의록 버전을 바꾸지 않는다")
    void returnsCurrentNamesAndStableAttendanceOrder() {
        var minute = create(member, List.of(colleague, leader));
        jdbcTemplate.update("UPDATE users SET name='이름 변경' WHERE id=?", member);
        jdbcTemplate.update("UPDATE users SET name='참석자 이름 변경' WHERE id=?", colleague);
        var detail = meetingMinuteService.get(leader, minute.id());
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
            mockMvc.perform(patch(path(minute.id())).with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(patch(path(minute.id())).with(as(colleague)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("expectedVersion", 0, "title", "안전한 편집",
                                "authorId", colleague, "teamId", otherTeamId, "id", 99999, "userId", manager))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authorId").value(member.toString()))
                .andExpect(jsonPath("$.teamId").value(teamId));
    }

    @Test @DisplayName("미승인·타 팀·탈퇴자·관리자 단독은 다섯 API 모두 접근할 수 없다")
    void rejectsEveryEndpointWithoutCurrentApproval() throws Exception {
        var minute = create(member, List.of());
        teamLeaveService.leaveTeam(member, teamId, null, null);
        for (UUID user : List.of(pending, rejected, outsider, member, manager)) {
            mockMvc.perform(get(collection()).with(as(user))).andExpect(status().isForbidden());
            mockMvc.perform(get(path(minute.id())).with(as(user))).andExpect(status().isForbidden());
            mockMvc.perform(post(collection()).with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"title\":\"추가\",\"meetingAt\":\"2026-10-27T19:00:00\"}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(patch(path(minute.id())).with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"expectedVersion\":0,\"content\":\"차단\"}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete(path(minute.id())).with(as(user)).with(csrf()).param("expectedVersion", "0"))
                    .andExpect(status().isForbidden());
        }
        assertThat(meetingMinuteService.get(leader, minute.id())).isEqualTo(minute);
    }

    @Test @DisplayName("관리자도 별도로 같은 팀 승인 소속이면 동일한 공동 관리 권한을 가진다")
    void permitsManagerWithSeparateApprovedTeamMembership() {
        addMember(manager, TeamMembershipStatus.APPROVED);
        var minute = create(manager, List.of(member));
        assertThat(meetingMinuteService.get(colleague, minute.id()).authorId()).isEqualTo(manager);
        meetingMinuteService.delete(member, minute.id(), 0);
        assertCode(() -> meetingMinuteService.get(manager, minute.id()), "MEETING_MINUTE_NOT_FOUND");
    }

    @Test @DisplayName("참석자 신규 추가는 같은 팀 승인 소속만 허용하고 잘못된 명단은 원본을 보존한다")
    void validatesOnlyNewApprovedAttendeesAtomically() throws Exception {
        var minute = create(member, List.of(leader));
        for (List<UUID> invalid : List.of(List.of(member, member), List.of(pending), List.of(rejected),
                List.of(outsider), List.of(manager), List.of(UUID.randomUUID()))) {
            mockMvc.perform(post(collection()).with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of("title", "잘못된 참석자", "meetingAt", "2026-10-27T19:00:00",
                                    "attendeeIds", invalid))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            mockMvc.perform(patch(path(minute.id())).with(as(colleague)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of("expectedVersion", 0, "title", "반영되면 안 됨", "attendeeIds", invalid))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(meetingMinuteService.get(member, minute.id())).isEqualTo(minute);
        assertThat(meetingMinuteService.list(member, teamId, 0, 20)).hasSize(1);
    }

    @Test @DisplayName("탈퇴한 작성자·참석자의 기록은 남고 명단 유지·제거는 가능하되 재추가는 현재 승인이 필요하다")
    void preservesDepartedAuthorsAndAttendeesWithoutBlockingEditing() throws Exception {
        var minute = create(member, List.of(member, colleague));
        teamLeaveService.leaveTeam(member, teamId, null, null);
        assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, member)).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM users WHERE id=?", Integer.class, member)).isOne();
        assertThat(meetingMinuteService.get(colleague, minute.id())).isEqualTo(minute);
        var retained = meetingMinuteService.update(colleague, minute.id(), updateRequest(Map.of("expectedVersion", 0,
                "attendeeIds", List.of(member, colleague), "decisions", "기존 참석자는 유지")));
        assertThat(retained.authorId()).isEqualTo(member);
        assertThat(retained.attendees()).hasSize(2);
        var removed = meetingMinuteService.update(colleague, minute.id(), updateRequest(Map.of("expectedVersion", 1, "attendeeIds", List.of())));
        assertThat(removed.attendees()).isEmpty();
        mockMvc.perform(patch(path(minute.id())).with(as(colleague)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("expectedVersion", 2, "attendeeIds", List.of(member)))))
                .andExpect(status().isBadRequest());
        assertThat(meetingMinuteService.get(colleague, minute.id())).isEqualTo(removed);
        assertCode(() -> meetingMinuteService.get(member, minute.id()), "FORBIDDEN");
    }

    @Test @DisplayName("회의록 작성·참석 기록은 관리자 참여자 제거를 막지 않고 제거 후에도 보존된다")
    void preservesRecordsAfterManagerRemoval() {
        var minute = create(member, List.of(member, colleague));
        assertThat(managerDashboardMemberQueryService.getMembers(manager, spaceId)).filteredOn(row -> row.userId().equals(member))
                .singleElement().satisfies(row -> assertThat(row.canRemove()).isTrue());
        spaceMembershipRemovalService.removeMember(manager, spaceId, member);
        assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, member)).isFalse();
        assertThat(meetingMinuteService.get(colleague, minute.id())).isEqualTo(minute);
        assertCode(() -> meetingMinuteService.get(member, minute.id()), "FORBIDDEN");
        meetingMinuteService.delete(colleague, minute.id(), 0);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM users WHERE id=?", Integer.class, member)).isOne();
    }

    @Test @DisplayName("리더 승계와 1인 팀에서도 공동 관리하고 마지막 팀원의 직접 탈퇴 제한은 유지한다")
    void allowsSingleRemainingMemberAfterLeaderSuccession() {
        var minute = create(leader, List.of(leader));
        teamLeaveService.leaveTeam(leader, teamId, member, null);
        teamLeaveService.leaveTeam(colleague, teamId, null, null);
        assertThat(meetingMinuteService.update(member, minute.id(), updateRequest(Map.of("expectedVersion", 0, "content", "1인 관리")))
                .authorId()).isEqualTo(leader);
        var additional = create(member, List.of());
        assertCode(() -> teamLeaveService.leaveTeam(member, teamId, null, null), "LAST_MEMBER_MUST_DELETE_TEAM");
        meetingMinuteService.delete(member, minute.id(), 1);
        meetingMinuteService.delete(member, additional.id(), 0);
    }

    @Test @DisplayName("유효 삭제 동의 중 쓰기는 막고 조회를 허용하며 취소 후에는 다시 편집한다")
    void freezesWritesForDeletionConsentOnly() {
        var minute = create(member, List.of(member));
        var request = teamDeletionService.createDeletionRequest(leader, teamId).response();
        assertThat(meetingMinuteService.get(member, minute.id())).isEqualTo(minute);
        assertThat(meetingMinuteService.list(member, teamId, 0, 20)).hasSize(1);
        assertCode(() -> create(member, List.of()), "TEAM_DELETION_IN_PROGRESS");
        assertCode(() -> meetingMinuteService.update(colleague, minute.id(), updateRequest(Map.of("expectedVersion", 0, "content", "동결"))),
                "TEAM_DELETION_IN_PROGRESS");
        assertCode(() -> meetingMinuteService.delete(colleague, minute.id(), 0), "TEAM_DELETION_IN_PROGRESS");
        assertThat(meetingMinuteService.get(member, minute.id())).isEqualTo(minute);
        teamDeletionService.updateDeletionConsent(member, request.id(), false);
        assertThat(meetingMinuteService.update(member, minute.id(), updateRequest(Map.of("expectedVersion", 0, "content", "동결 해제")))
                .version()).isEqualTo(1);
    }

    @Test @DisplayName("MID 구성 고정·FINAL 마감·팀빌딩 기간 종료와 독립적으로 회의록을 관리한다")
    void allowsMinutesAfterMidAndFinalWithoutChangingEvaluationState() {
        // 다른 1인 팀이 MID 개방을 막지 않도록 이 테스트의 평가 대상 팀만 남긴다.
        jdbcTemplate.update("DELETE FROM teams WHERE id=?", otherTeamId);
        when(clock.instant()).thenReturn(NOW.plusSeconds(2 * 86400));
        var mid = evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.MID, now(), now().plusHours(1)));
        processSchedulesAndGetRound(manager, mid.id());
        var midMinute = create(member, List.of());
        var finalRound = evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL,
                mid.closesAt(), mid.closesAt().plusHours(1)));
        when(clock.instant()).thenReturn(finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)));
        var before = unrelatedState();
        var finalMinute = create(colleague, List.of(member));
        meetingMinuteService.update(colleague, midMinute.id(), updateRequest(Map.of("expectedVersion", 0, "content", "마감 후 독립 기록")));
        meetingMinuteService.delete(member, finalMinute.id(), 0);
        assertThat(unrelatedState()).isEqualTo(before);
        assertThat(meetingMinuteService.get(member, midMinute.id()).version()).isEqualTo(1);
    }

    @Test @DisplayName("최종 팀 삭제는 회의록과 명단을 함께 지우고 계정·다른 팀 자료는 보존한다")
    void cascadesOnlyAtFinalTeamDeletion() {
        var minute = create(member, List.of(member, leader));
        var other = meetingMinuteService.create(outsider, otherTeamId, createRequest(Map.of("title", "다른 팀 기록",
                "meetingAt", "2026-10-27T19:00:00", "attendeeIds", List.of(outsider))));
        var request = teamDeletionService.createDeletionRequest(leader, teamId).response();
        for (UUID user : List.of(leader, member, colleague)) teamDeletionService.updateDeletionConsent(user, request.id(), true);
        var ready = teamDeletionService.getDeletionRequest(leader, teamId);
        teamDeletionService.deleteTeam(leader, teamId, ready.id(), ready.version());
        assertCode(() -> meetingMinuteService.get(member, minute.id()), "MEETING_MINUTE_NOT_FOUND");
        assertThat(meetingMinuteService.get(outsider, other.id())).isEqualTo(other);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM meeting_minutes", Integer.class)).isOne();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM meeting_minute_attendees", Integer.class)).isOne();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM users", Integer.class)).isEqualTo(7);
    }

    @Test @DisplayName("입력의 null·필수값·길이·날짜·참석자 배열 경계를 검증하고 빈 값은 유지한다")
    void validatesRequestBoundariesAndPresence() throws Exception {
        var minute = create(member, List.of(member));
        var baseline = meetingMinuteService.get(member, minute.id());
        for (String field : List.of("title", "meetingAt", "agenda", "content", "decisions", "attendeeIds")) {
            var creating = jsonMapper.createObjectNode().put("title", "제목").put("meetingAt", "2026-10-27T19:00:00");
            creating.putNull(field);
            invalidCreate(creating.toString());
            invalidPatch(minute.id(), "{\"expectedVersion\":0,\"" + field + "\":null}");
        }
        for (String invalid : List.of("{}", "{\"title\":\"제목\"}", "{\"meetingAt\":\"2026-10-27T19:00:00\"}",
                "{\"title\":\" \",\"meetingAt\":\"2026-10-27T19:00:00\"}")) invalidCreate(invalid);
        for (String field : List.of("title", "agenda", "content", "decisions")) {
            int limit = field.equals("title") ? 100 : field.equals("content") ? 20000 : 5000;
            var creating = jsonMapper.createObjectNode().put("title", "제목").put("meetingAt", "2026-10-27T19:00:00")
                    .put(field, "가".repeat(limit + 1));
            invalidCreate(creating.toString());
            invalidPatch(minute.id(), jsonMapper.createObjectNode().put("expectedVersion", 0).put(field, "가".repeat(limit + 1)).toString());
        }
        for (String value : List.of("2026-10-27T19:00:00Z", "2026-10-27T19:00:00+09:00", "0000-01-01T00:00:00",
                "+10000-01-01T00:00:00", "2026-02-30T10:00:00")) {
            invalidCreate(jsonMapper.writeValueAsString(Map.of("title", "제목", "meetingAt", value)));
            invalidPatch(minute.id(), jsonMapper.writeValueAsString(Map.of("expectedVersion", 0, "meetingAt", value)));
        }
        for (String values : List.of("null", "[null]", "[\"bad-uuid\"]", "{}", "\"not-array\"")) {
            invalidCreate("{\"title\":\"제목\",\"meetingAt\":\"2026-10-27T19:00:00\",\"attendeeIds\":" + values + "}");
            invalidPatch(minute.id(), "{\"expectedVersion\":0,\"attendeeIds\":" + values + "}");
        }
        List<UUID> tooMany = java.util.stream.IntStream.range(0, 101).mapToObj(index -> UUID.randomUUID()).toList();
        invalidCreate(jsonMapper.writeValueAsString(Map.of("title", "제목", "meetingAt", "2026-10-27T19:00:00", "attendeeIds", tooMany)));
        invalidPatch(minute.id(), jsonMapper.writeValueAsString(Map.of("expectedVersion", 0, "attendeeIds", tooMany)));
        for (String body : List.of("{\"title\":\"제목\"}", "{\"expectedVersion\":-1,\"title\":\"제목\"}",
                "{\"expectedVersion\":null,\"title\":\"제목\"}", "{\"expectedVersion\":0,\"title\":\" \"}")) {
            invalidPatch(minute.id(), body);
        }
        assertThat(meetingMinuteService.get(member, minute.id())).isEqualTo(baseline);
        String boundary = jsonMapper.writeValueAsString(Map.of("title", " "+"가".repeat(100)+" ", "meetingAt", "0001-01-01T00:00:00",
                "agenda", "가".repeat(5000), "content", "가".repeat(20000), "decisions", "가".repeat(5000)));
        mockMvc.perform(post(collection()).with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(boundary))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.title").value("가".repeat(100)));
        mockMvc.perform(patch(path(minute.id())).with(as(colleague)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":0,\"agenda\":\"\",\"content\":\"\",\"decisions\":\"\",\"attendeeIds\":[],\"meetingAt\":\"9999-12-31T23:59:59\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.attendees.length()").value(0));
    }

    @Test @DisplayName("참석자 상한100명은 허용하고 목록은 본문 없이 개수를 반환한다")
    void acceptsOneHundredAttendees() {
        List<UUID> attendees = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            UUID attendee = user("참석자" + index);
            spaceMembershipRepository.save(new SpaceMembership(spaceId, attendee, SpaceMemberRole.USER));
            addMember(attendee, TeamMembershipStatus.APPROVED);
            attendees.add(attendee);
        }
        var minute = create(member, attendees);
        assertThat(minute.attendees()).hasSize(100);
        assertThat(meetingMinuteService.list(member, teamId, 0, 20).getFirst().attendeeCount()).isEqualTo(100);
    }

    @Test @DisplayName("회의일시·ID 내림차순 정렬 후 페이지를 자르고 기본값·빈 결과·입력 경계를 적용한다")
    void sortsBeforePaginationAndValidatesQuery() throws Exception {
        var first = create(member, List.of());
        var second = create(colleague, List.of());
        var future = meetingMinuteService.create(member, teamId, createRequest(Map.of("title", "미래", "meetingAt", "2027-01-01T00:00:00")));
        assertThat(list()).extracting(row -> row.get("id").asLong()).containsExactly(future.id(), second.id(), first.id());
        mockMvc.perform(get(collection()).with(as(member)).param("size", "1").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(second.id()));
        mockMvc.perform(get(collection()).with(as(member)).param("size", "1").param("page", "3"))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        mockMvc.perform(get(collection()).with(as(member)).param("size", "100").param("page", "2147483647"))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        for (Map.Entry<String, String> invalid : List.of(Map.entry("page", "-1"), Map.entry("page", "x"),
                Map.entry("size", "0"), Map.entry("size", "101"), Map.entry("size", "1.5"))) {
            mockMvc.perform(get(collection()).with(as(member)).param(invalid.getKey(), invalid.getValue()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(get(collection()).with(as(member)).param("teamId", otherTeamId.toString()).param("q", "미일치"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
        for (int index = 0; index < 18; index++) create(member, List.of());
        assertThat(list()).hasSize(20);
        mockMvc.perform(get(collection()).with(as(member)).param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(get("/api/teams/{id}/meeting-minutes", otherTeamId).with(as(outsider)))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test @DisplayName("세션·CSRF·없는 자원·경로·필수 삭제 버전 오류를 공통 응답으로 반환한다")
    void validatesAuthenticationAndRouteErrors() throws Exception {
        var minute = create(member, List.of());
        mockMvc.perform(get(collection())).andExpect(status().isUnauthorized());
        mockMvc.perform(get(path(minute.id()))).andExpect(status().isUnauthorized());
        mockMvc.perform(post(collection()).with(as(member)).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        mockMvc.perform(patch(path(minute.id())).with(as(member)).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(path(minute.id())).with(as(member)).param("expectedVersion", "0"))
                .andExpect(status().isForbidden());
        for (String id : List.of("0", "-1", "bad")) {
            mockMvc.perform(get("/api/teams/" + id + "/meeting-minutes").with(as(member))).andExpect(status().isBadRequest());
            mockMvc.perform(get("/api/meeting-minutes/" + id).with(as(member))).andExpect(status().isBadRequest());
        }
        mockMvc.perform(get("/api/teams/99999999/meeting-minutes").with(as(member))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mockMvc.perform(post("/api/teams/99999999/meeting-minutes").with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"제목\",\"meetingAt\":\"2026-10-27T19:00:00\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mockMvc.perform(get(path(99999999)).with(as(member))).andExpect(status().isNotFound());
        mockMvc.perform(delete(path(minute.id())).with(as(member)).with(csrf())).andExpect(status().isBadRequest());
        for (String value : List.of("-1", "bad")) {
            mockMvc.perform(delete(path(minute.id())).with(as(member)).with(csrf()).param("expectedVersion", value))
                    .andExpect(status().isBadRequest());
        }
        meetingMinuteService.delete(member, minute.id(), 0);
        mockMvc.perform(delete(path(minute.id())).with(as(member)).with(csrf()).param("expectedVersion", "0"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MEETING_MINUTE_NOT_FOUND"));
    }

    @Test @DisplayName("동일 값 수정도 버전·수정 시각은 증가하고 오래된 버전은 원문·명단을 보존한다")
    void versionsEverySuccessfulPatchAndRejectsStaleWrites() {
        var minute = create(member, List.of(member));
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        var unchanged = meetingMinuteService.update(colleague, minute.id(), updateRequest(Map.of("expectedVersion", 0, "title", minute.title())));
        assertThat(unchanged.version()).isEqualTo(1);
        assertThat(unchanged.updatedAt()).isAfter(minute.updatedAt());
        assertThat(unchanged.createdAt()).isEqualTo(minute.createdAt());
        assertCode(() -> meetingMinuteService.update(member, minute.id(), updateRequest(Map.of("expectedVersion", 0, "content", "오래된 버전"))),
                "MEETING_MINUTE_VERSION_CONFLICT");
        assertCode(() -> meetingMinuteService.delete(member, minute.id(), 0), "MEETING_MINUTE_VERSION_CONFLICT");
        assertThat(meetingMinuteService.get(member, minute.id())).isEqualTo(unchanged);
    }

    @Test @DisplayName("생성·수정의 서버 시각은 PostgreSQL 정밀도로 반환하여 재조회와 최초 작성 시각이 일치한다")
    void keepsServerTimestampsStableAcrossRoundTrips() {
        when(clock.instant()).thenReturn(NOW.plusNanos(123456789));
        var minute = create(member, List.of());
        assertThat(meetingMinuteService.get(member, minute.id())).isEqualTo(minute);
        when(clock.instant()).thenReturn(NOW.plusSeconds(1).plusNanos(987654321));
        var updated = meetingMinuteService.update(colleague, minute.id(), updateRequest(Map.of("expectedVersion", 0, "content", "시각 보존")));
        assertThat(meetingMinuteService.get(member, minute.id())).isEqualTo(updated);
        assertThat(updated.createdAt()).isEqualTo(minute.createdAt());
    }

    @Test @DisplayName("같은 버전의 공동 수정·삭제 경합은 하나만 성공한다")
    void serializesConcurrentVersionedWrites() throws Exception {
        var minute = create(member, List.of(member));
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var editing = executor.submit(() -> { await(start); return outcome(() -> meetingMinuteService.update(member, minute.id(),
                    updateRequest(Map.of("expectedVersion", 0, "content", "공동 수정")))); });
            var removing = executor.submit(() -> { await(start); return outcome(() -> meetingMinuteService.delete(colleague, minute.id(), 0)); });
            start.countDown();
            var results = List.of(editing.get(10, TimeUnit.SECONDS), removing.get(10, TimeUnit.SECONDS));
            assertThat(results.stream().filter("OK"::equals)).hasSize(1);
            assertThat(results).allMatch(code -> List.of("OK", "MEETING_MINUTE_NOT_FOUND", "MEETING_MINUTE_VERSION_CONFLICT").contains(code));
        } finally { start.countDown(); executor.shutdownNow(); }
    }

    @Test @DisplayName("참여자 제거가 선행하면 대기 중인 회의록 편집은 최신 권한으로 거절한다")
    void rechecksMembershipAfterWaitingForRemoval() throws Exception {
        var minute = create(member, List.of(member));
        var executor = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        try {
            var editing = new TransactionTemplate(platformTransactionManager).execute(transaction -> {
                spaceMembershipRemovalService.removeMember(manager, spaceId, member);
                var future = executor.submit(() -> { started.countDown(); return outcome(() -> meetingMinuteService.update(member, minute.id(),
                        updateRequest(Map.of("expectedVersion", 0, "content", "권한 없는 수정")))); });
                await(started);
                assertThatThrownBy(() -> future.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            assertThat(editing.get(10, TimeUnit.SECONDS)).isEqualTo("FORBIDDEN");
            assertThat(meetingMinuteService.get(colleague, minute.id())).isEqualTo(minute);
        } finally { executor.shutdownNow(); }
    }

    @Test @DisplayName("편집이 먼저 커밋되면 뒤따른 참여자 제거는 기록을 보존하고 이후 접근만 회수한다")
    void preservesEditCommittedBeforeRemoval() throws Exception {
        var minute = create(member, List.of(member));
        var executor = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        try {
            var removing = new TransactionTemplate(platformTransactionManager).execute(transaction -> {
                meetingMinuteService.update(member, minute.id(), updateRequest(Map.of("expectedVersion", 0, "content", "먼저 커밋된 내용")));
                var future = executor.submit(() -> { started.countDown(); spaceMembershipRemovalService.removeMember(manager, spaceId, member); });
                await(started);
                assertThatThrownBy(() -> future.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            removing.get(10, TimeUnit.SECONDS);
            assertThat(meetingMinuteService.get(colleague, minute.id()).content()).isEqualTo("먼저 커밋된 내용");
            assertCode(() -> meetingMinuteService.get(member, minute.id()), "FORBIDDEN");
        } finally { executor.shutdownNow(); }
    }

    @Test @DisplayName("최종 팀 삭제를 기다린 편집은 회의록 없음으로 종료하고 고아 명단을 남기지 않는다")
    void returnsMinuteNotFoundAfterConcurrentTeamDeletion() throws Exception {
        var minute = create(member, List.of(member));
        var request = teamDeletionService.createDeletionRequest(leader, teamId).response();
        for (UUID user : List.of(leader, member, colleague)) teamDeletionService.updateDeletionConsent(user, request.id(), true);
        var ready = teamDeletionService.getDeletionRequest(leader, teamId);
        var executor = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        try {
            var editing = new TransactionTemplate(platformTransactionManager).execute(transaction -> {
                teamDeletionService.deleteTeam(leader, teamId, ready.id(), ready.version());
                var future = executor.submit(() -> { started.countDown(); return outcome(() -> meetingMinuteService.update(member, minute.id(),
                        updateRequest(Map.of("expectedVersion", 0, "content", "삭제 후 변경")))); });
                await(started);
                assertThatThrownBy(() -> future.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            assertThat(editing.get(10, TimeUnit.SECONDS)).isEqualTo("MEETING_MINUTE_NOT_FOUND");
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM meeting_minute_attendees", Integer.class)).isZero();
        } finally { executor.shutdownNow(); }
    }

    @Test @DisplayName("명단 저장·회의록 삭제 실패는 원문·참석자·버전을 함께 롤백한다")
    void rollsBackMeetingAndAttendanceOnDatabaseFailure() {
        var minute = create(member, List.of(member));
        jdbcTemplate.execute("CREATE FUNCTION reject_minute_attendance() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test failure'; END $$");
        jdbcTemplate.execute("CREATE TRIGGER reject_minute_attendance BEFORE INSERT OR DELETE ON meeting_minute_attendees FOR EACH ROW EXECUTE FUNCTION reject_minute_attendance()");
        try {
            assertThatThrownBy(() -> meetingMinuteService.update(member, minute.id(), updateRequest(Map.of("expectedVersion", 0,
                    "content", "롤백할 원문", "attendeeIds", List.of(leader))))).isInstanceOf(RuntimeException.class);
            assertThat(meetingMinuteService.get(member, minute.id())).isEqualTo(minute);
            assertThatThrownBy(() -> meetingMinuteService.delete(member, minute.id(), 0)).isInstanceOf(RuntimeException.class);
            assertThat(meetingMinuteService.get(member, minute.id())).isEqualTo(minute);
            assertThatThrownBy(() -> create(member, List.of(leader))).isInstanceOf(RuntimeException.class);
            assertThat(meetingMinuteService.list(member, teamId, 0, 20)).hasSize(1);
        } finally {
            jdbcTemplate.execute("DROP TRIGGER reject_minute_attendance ON meeting_minute_attendees");
            jdbcTemplate.execute("DROP FUNCTION reject_minute_attendance()");
        }
    }

    @Test @DisplayName("본문·참석자·현재 표시명을 동시에 바꾸어도 상세와 목록은 같은 시점 조합을 반환한다")
    void readsMeetingAndNamesFromOneSnapshot() throws Exception {
        var minute = create(member, List.of(colleague));
        var initial = new TransactionTemplate(platformTransactionManager);
        initial.executeWithoutResult(transaction -> changeSnapshot(minute.id(), "A"));
        var executor = Executors.newSingleThreadExecutor();
        var start = new CountDownLatch(1);
        try {
            var writing = executor.submit(() -> {
                await(start);
                for (int index = 0; index < 50; index++) {
                    String marker = index % 2 == 0 ? "B" : "A";
                    new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> changeSnapshot(minute.id(), marker));
                }
            });
            start.countDown();
            for (int index = 0; index < 70; index++) {
                var detail = meetingMinuteService.get(member, minute.id());
                assertThat(detail.content()).isEqualTo(detail.title());
                assertThat(detail.authorName()).isEqualTo(detail.title());
                assertThat(detail.attendees()).singleElement().satisfies(attendee -> assertThat(attendee.name()).isEqualTo(detail.title()));
                var summary = meetingMinuteService.list(member, teamId, 0, 20).getFirst();
                assertThat(summary.authorName()).isEqualTo(summary.title());
                assertThat(summary.attendeeCount()).isEqualTo(1);
            }
            writing.get(10, TimeUnit.SECONDS);
        } finally { start.countDown(); executor.shutdownNow(); }
    }

    private void changeSnapshot(long id, String marker) {
        jdbcTemplate.update("UPDATE meeting_minutes SET title=?,content=? WHERE id=?", marker, marker, id);
        jdbcTemplate.update("UPDATE users SET name=? WHERE id IN (?,?)", marker, member, colleague);
        jdbcTemplate.update("DELETE FROM meeting_minute_attendees WHERE meeting_minute_id=?", id);
        jdbcTemplate.update("INSERT INTO meeting_minute_attendees(meeting_minute_id,user_id) VALUES(?,?)", id, colleague);
    }

    private void invalidCreate(String body) throws Exception {
        mockMvc.perform(post(collection()).with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    private void invalidPatch(long id, String body) throws Exception {
        mockMvc.perform(patch(path(id)).with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    private void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("경합 검증 대기 시간 초과");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    private String outcome(Runnable action) {
        try { action.run(); return "OK"; } catch (ApiException exception) { return exception.getCode(); }
    }

    private List<List<Map<String, Object>>> unrelatedState() {
        return List.of("tasks", "task_assignments", "deliverables", "calendar_events", "activity_logs", "evaluation_rounds",
                        "evaluation_round_participants", "contribution_reports").stream()
                .map(table -> jdbcTemplate.queryForList("SELECT * FROM " + table + " ORDER BY 1")).toList();
    }

    private void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOf(ApiException.class).extracting("code").isEqualTo(code);
    }

    private MeetingMinuteResponse create(UUID author, List<UUID> attendees) {
        return meetingMinuteService.create(author, teamId, createRequest(Map.of("title", "회의록", "meetingAt", "2026-10-27T19:00:00",
                "attendeeIds", attendees)));
    }

    private CreateMeetingMinuteRequest createRequest(Object body) {
        return jsonMapper.readValue(jsonMapper.writeValueAsString(body), CreateMeetingMinuteRequest.class);
    }

    private UpdateMeetingMinuteRequest updateRequest(Object body) {
        return jsonMapper.readValue(jsonMapper.writeValueAsString(body), UpdateMeetingMinuteRequest.class);
    }

    private JsonNode list() throws Exception {
        return jsonMapper.readTree(mockMvc.perform(get(collection()).with(as(member))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private UUID user(String name) {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", name)).id();
    }

    private void addMember(UUID user, TeamMembershipStatus status) {
        teamMembershipRepository.save(new TeamMembership(teamId, spaceId, user, status, now()));
    }

    private LocalDateTime now() { return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.ofHours(9)); }
    private String collection() { return "/api/teams/" + teamId + "/meeting-minutes"; }
    private String path(long id) { return "/api/meeting-minutes/" + id; }
    private RequestPostProcessor as(UUID user) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(user.toString(), null, List.of()));
    }
}
