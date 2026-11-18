package com.fairplay.teamhome;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamLeaveService;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import com.fairplay.teamhome.dto.CalendarEventRequest;
import com.fairplay.teamhome.dto.CalendarEventResponse;
import com.fairplay.teamhome.dto.CalendarSchedule;
import com.fairplay.teamhome.dto.UpdateCalendarEventRequest;
import com.fairplay.teamhome.dto.UpdateHomePreferencesRequest;
import com.fairplay.teamhome.service.CalendarEventService;
import com.fairplay.teamhome.service.HomePreferencesService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class TeamHomeIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-21T03:00:00Z");
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired TeamLeaveService teamLeaveService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired CalendarEventService calendarEventService;
    @Autowired HomePreferencesService homePreferencesService;
    @MockitoBean Clock clock;
    UUID manager;
    UUID leader;
    UUID member;
    UUID colleague;
    UUID pending;
    Long teamId;
    Long spaceId;

    @BeforeEach
    void prepareTeam() {
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        manager = user(); leader = user(); member = user(); colleague = user(); pending = user();
        var space = spaceService.createSpace(manager, "팀 홈 계약", null, now().plusDays(5), now().plusDays(30));
        spaceId = space.getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, now().minusDays(1), now().plusDays(1), space.getVersion());
        for (UUID userId : List.of(leader, member, colleague, pending)) {
            spaceMembershipRepository.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER));
        }
        teamId = teamService.createTeam(leader, spaceId, "팀 홈").id();
        for (UUID userId : List.of(member, colleague)) {
            teamApplicationService.decideApplication(leader, teamApplicationService.apply(userId, teamId).getId(), TeamMembershipStatus.APPROVED);
        }
        teamApplicationService.apply(pending, teamId);
    }

    @Test @DisplayName("팀원 모두가 타인의 일정을 수정·삭제하며 한국 시간과 원본 작성자를 유지한다")
    void sharesEditingAndDeletionBetweenOrdinaryMembers() throws Exception {
        var request = event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00");
        JsonNode created = jsonMapper.readTree(mockMvc.perform(post("/api/teams/{id}/calendar-events", teamId)
                        .with(as(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.title").value("공유 일정"))
                .andExpect(jsonPath("$.startAt").value("2026-10-21T10:00:00"))
                .andExpect(jsonPath("$.version").value(0)).andReturn().getResponse().getContentAsString());
        long eventId = created.path("id").asLong();
        mockMvc.perform(patch("/api/calendar-events/{id}", eventId).with(as(colleague)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(update(0, request))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.authorId").value(member.toString()));
        mockMvc.perform(delete("/api/calendar-events/{id}", eventId).param("expectedVersion", "1")
                        .with(as(colleague)).with(csrf())).andExpect(status().isNoContent()).andExpect(content().string(""));
        mockMvc.perform(delete("/api/calendar-events/{id}", eventId).param("expectedVersion", "1")
                        .with(as(colleague)).with(csrf())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CALENDAR_EVENT_NOT_FOUND"));
    }

    @Test @DisplayName("연속 기간은 조회 시작과 겹치면 반환하며 종료 경계는 제외한다")
    void returnsContinuousRangeOnlyWhileOverlapping() throws Exception {
        var event = calendarEventService.create(member, teamId, event("range", "2026-10-20T10:00:00", "2026-10-23T11:00:00"));
        assertThat(list("2026-10-21", "2026-10-22")).extracting(CalendarEventResponse::id).containsExactly(event.id());
        assertThat(list("2026-10-23", "2026-10-23")).hasSize(1);
        assertThat(list("2026-10-24", "2026-10-24")).isEmpty();
        calendarEventService.create(member, teamId, event("range", "2026-10-20T10:00:00", "2026-10-21T00:00:00"));
        assertThat(list("2026-10-21", "2026-10-21")).hasSize(1);
    }

    @Test @DisplayName("주간 반복은 요일·시작일·포함 종료일을 적용하고 규칙을 한 번만 반환한다")
    void filtersWeeklyRulesByActualOccurrences() {
        var weekly = request("2026-10-21T10:00:00", "2026-10-21T11:00:00", false,
                new CalendarSchedule("repeat", null, "weekly", List.of(5, 1), LocalDate.parse("2026-11-02")));
        var created = calendarEventService.create(member, teamId, weekly);
        assertThat(created.schedule().weekdays()).containsExactly(1, 5);
        assertThat(list("2026-10-21", "2026-10-22")).isEmpty();
        assertThat(list("2026-10-23", "2026-11-02")).hasSize(1);
        assertThat(list("2026-11-02", "2026-11-02")).hasSize(1);
        assertThat(list("2026-11-03", "2026-11-10")).isEmpty();
    }

    @Test @DisplayName("월간 31일과 연간 윤일은 존재하지 않는 날짜를 건너뛰고 무기한 반복을 조회한다")
    void skipsMissingMonthlyAndYearlyDates() {
        calendarEventService.create(member, teamId, request("2024-01-31T10:00:00", "2024-01-31T11:00:00", false,
                new CalendarSchedule("repeat", null, "monthly", null, null)));
        calendarEventService.create(member, teamId, request("2024-02-29T10:00:00", "2024-02-29T11:00:00", false,
                new CalendarSchedule("repeat", null, "yearly", null, null)));
        assertThat(list("2025-02-01", "2025-02-28")).isEmpty();
        assertThat(list("2025-03-01", "2025-03-31")).hasSize(1);
        assertThat(list("2028-02-01", "2028-02-29")).hasSize(1);
    }

    @Test @DisplayName("다중 날짜와 자정을 넘는 반복은 실제 겹치는 날짜에만 조회된다")
    void handlesMultipleDatesAndOvernightOccurrences() {
        calendarEventService.create(member, teamId, request("2026-10-21T23:00:00", "2026-10-22T01:00:00", false,
                new CalendarSchedule("multiple", List.of(LocalDate.parse("2026-10-23"), LocalDate.parse("2026-10-21")), null, null, null)));
        assertThat(list("2026-10-22", "2026-10-22")).hasSize(1);
        assertThat(list("2026-10-24", "2026-10-24")).hasSize(1);
        assertThat(list("2026-10-25", "2026-10-25")).isEmpty();
        calendarEventService.create(member, teamId, request("2026-10-21T23:00:00", "2026-10-22T01:00:00", false,
                new CalendarSchedule("repeat", null, "weekly", List.of(3), LocalDate.parse("2026-10-21"))));
        assertThat(list("2026-10-22", "2026-10-22")).hasSize(2);
    }

    @Test @DisplayName("월 조회는 이미 끝난 월내 일정과 양쪽 달에 걸친 기간을 포함하고 구간 밖 일정은 제외한다")
    void returnsAllOverlappingEventsRegardlessOfCurrentTime() {
        var encompassing = calendarEventService.create(member, teamId, event("range", "2026-09-01T10:00:00", "2026-11-01T10:00:00"));
        var entering = calendarEventService.create(member, teamId, event("range", "2026-09-30T23:00:00", "2026-10-02T01:00:00"));
        var finished = calendarEventService.create(member, teamId, event("single", "2026-10-05T10:00:00", "2026-10-05T11:00:00"));
        var leaving = calendarEventService.create(member, teamId, event("range", "2026-10-30T10:00:00", "2026-11-02T10:00:00"));
        calendarEventService.create(member, teamId, event("single", "2026-09-30T23:00:00", "2026-10-01T00:00:00"));
        calendarEventService.create(member, teamId, event("single", "2026-11-01T00:00:00", "2026-11-01T01:00:00"));

        assertThat(list("2026-10-01", "2026-10-31")).extracting(CalendarEventResponse::id)
                .containsExactly(encompassing.id(), entering.id(), finished.id(), leaving.id());
    }

    @Test @DisplayName("마지막 반복·다중 날짜가 전날이어도 자정을 넘어 겹치면 포함하고 종료 정각부터는 제외한다")
    void retainsLastOvernightOccurrenceAcrossMonths() {
        var lastDate = LocalDate.parse("2026-09-30");
        var schedules = List.of(
                new CalendarSchedule("repeat", null, "weekly", List.of(3), lastDate),
                new CalendarSchedule("repeat", null, "monthly", null, lastDate),
                new CalendarSchedule("repeat", null, "yearly", null, lastDate),
                new CalendarSchedule("multiple", List.of(lastDate, LocalDate.parse("2025-09-30")), null, null, null));
        var overlappingIds = new ArrayList<Long>();
        for (var schedule : schedules) {
            overlappingIds.add(calendarEventService.create(member, teamId,
                    request("2025-09-30T23:00:00", "2025-10-01T01:00:00", false, schedule)).id());
            calendarEventService.create(member, teamId,
                    request("2025-09-30T23:00:00", "2025-10-01T00:00:00", false, schedule));
        }

        assertThat(list("2026-10-01", "2026-10-01")).extracting(CalendarEventResponse::id)
                .containsExactlyElementsOf(overlappingIds);
        assertThat(list("2026-10-02", "2026-10-02")).isEmpty();
    }

    @Test @DisplayName("종일 일정의 종료는 미포함이고 62일 조회와 빈 결과를 지원한다")
    void validatesWindowAndAllDayBoundaries() throws Exception {
        calendarEventService.create(member, teamId, request("2026-10-21T00:00:00", "2026-10-22T00:00:00", true,
                new CalendarSchedule("single", null, null, null, null)));
        assertThat(list("2026-10-22", "2026-10-22")).isEmpty();
        mockMvc.perform(get("/api/teams/{id}/calendar-events", teamId).with(as(member))
                        .param("from", "2026-10-01").param("to", "2026-12-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        for (String[] dates : List.of(new String[]{"2026-10-01", "2026-12-02"},
                new String[]{"2026-10-22", "2026-10-21"}, new String[]{"invalid", "2026-10-21"})) {
            mockMvc.perform(get("/api/teams/{id}/calendar-events", teamId).with(as(member))
                            .param("from", dates[0]).param("to", dates[1]))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    @ParameterizedTest @ValueSource(strings = {
            "{\"title\":\" \"}", "{\"title\":null}", "{\"notes\":null}", "{\"kind\":\"invalid\"}",
            "{\"startAt\":\"2026-10-21T10:00:00Z\"}", "{\"endAt\":\"2026-10-21T10:00:00\"}",
            "{\"allDay\":true}", "{\"schedule\":{\"mode\":\"unknown\"}}",
            "{\"schedule\":{\"mode\":\"repeat\",\"frequency\":\"weekly\",\"weekdays\":[1,1]}}",
            "{\"schedule\":{\"mode\":\"repeat\",\"frequency\":\"weekly\",\"weekdays\":[7]}}",
            "{\"schedule\":{\"mode\":\"repeat\",\"frequency\":\"monthly\",\"until\":\"2026-10-20\"}}",
            "{\"schedule\":{\"mode\":\"multiple\",\"dates\":[\"2026-10-22\"]}}",
            "{\"schedule\":{\"mode\":\"single\",\"weekdays\":[1]}}"
    }) @DisplayName("잘못된 일정 필드와 모드별 조합은400이고 기존 일정은 보존한다")
    void rejectsInvalidCalendarPayloads(String change) throws Exception {
        JsonNode payload = jsonMapper.valueToTree(event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00"));
        ((ObjectNode) payload).setAll((ObjectNode) jsonMapper.readTree(change));
        mockMvc.perform(post("/api/teams/{id}/calendar-events", teamId).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertThat(list("2026-10-21", "2026-10-21")).isEmpty();
    }

    @Test @DisplayName("버전 불일치 수정·삭제는409이며 같은 버전 동시 수정은 하나만 적용한다")
    void serializesVersionedEditsAndPreservesConflicts() throws Exception {
        var request = event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00");
        var created = calendarEventService.create(member, teamId, request);
        var results = concurrently(() -> editResult(colleague, created.id(), update(0, request)),
                () -> editResult(leader, created.id(), update(0, request)));
        assertThat(results).containsExactlyInAnyOrder("updated", "CALENDAR_EVENT_VERSION_CONFLICT");
        mockMvc.perform(delete("/api/calendar-events/{id}", created.id()).with(as(colleague)).with(csrf())
                        .param("expectedVersion", "0"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CALENDAR_EVENT_VERSION_CONFLICT"));
        assertThat(list("2026-10-21", "2026-10-21")).singleElement().satisfies(e -> assertThat(e.version()).isEqualTo(1));
    }

    @Test @DisplayName("관리자·대기 신청자·외부 사용자는 일정과 개인 설정에 접근할 수 없다")
    void enforcesApprovedMembershipAndCsrf() throws Exception {
        var created = calendarEventService.create(member, teamId, event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00"));
        for (UUID userId : List.of(manager, pending, user())) {
            mockMvc.perform(get("/api/teams/{id}/calendar-events", teamId).with(as(userId))
                            .param("from", "2026-10-21").param("to", "2026-10-21")).andExpect(status().isForbidden());
            mockMvc.perform(get("/api/teams/{id}/home-preferences/me", teamId).with(as(userId))).andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/calendar-events/{id}", created.id()).with(as(userId)).with(csrf())
                            .param("expectedVersion", "0")).andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/teams/{id}/home-preferences/me", teamId)).andExpect(status().isUnauthorized());
        mockMvc.perform(patch("/api/teams/{id}/home-preferences/me", teamId).with(as(member))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"메모\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        mockMvc.perform(get("/api/teams/{id}/home-preferences/me", Long.MAX_VALUE).with(as(member)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
    }

    @Test @DisplayName("개인 설정은 기본값·빈 위젯·순서·부분 변경과 사용자·팀 격리를 유지한다")
    void isolatesPreferencesAndPreservesUnchangedFields() throws Exception {
        mockMvc.perform(get("/api/teams/{id}/home-preferences/me", teamId).with(as(member)))
                .andExpect(jsonPath("$.widgets.length()").value(3))
                .andExpect(jsonPath("$.widgets[0]").value("calendar"))
                .andExpect(jsonPath("$.widgets[1]").value("attention"))
                .andExpect(jsonPath("$.widgets[2]").value("progress"))
                .andExpect(jsonPath("$.memo").value(""));
        patchPreferences(member, "{\"widgets\":[]}").andExpect(status().isOk())
                .andExpect(jsonPath("$.widgets").isEmpty()).andExpect(jsonPath("$.memo").value(""));
        patchPreferences(member, "{\"memo\":\"개인 메모\",\"userId\":\"" + colleague + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.widgets").isEmpty());
        assertThat(homePreferencesService.get(member, teamId).memo()).isEqualTo("개인 메모");
        assertThat(homePreferencesService.get(colleague, teamId).memo()).isEmpty();
        patchPreferences(member, "{\"widgets\":[\"memo\",\"calendar\"],\"memo\":\"\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.widgets[0]").value("memo"));
        long otherTeam = teamService.createTeam(pendingAfterCancellation(), spaceId, "별도 팀").id();
        assertThat(homePreferencesService.get(pending, otherTeam).widgets()).containsExactly("calendar", "attention", "progress");
    }

    @ParameterizedTest @ValueSource(strings = {"{}", "{\"memo\":null}", "{\"widgets\":null}",
            "{\"widgets\":[null]}", "{\"widgets\":[\"calendar\",\"calendar\"]}", "{\"widgets\":[\"unknown\"]}"})
    @DisplayName("비어있거나 null·중복·미지원 위젯인 설정 변경은400이다")
    void rejectsInvalidPreferences(String payload) throws Exception {
        patchPreferences(member, payload).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test @DisplayName("다른 기기의 서로 다른 설정 변경은 처음 저장할 때도 둘 다 보존한다")
    void preservesConcurrentPartialPreferences() throws Exception {
        concurrently(() -> homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(List.of(), null)),
                () -> homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(null, "동시 메모")));
        var saved = homePreferencesService.get(member, teamId);
        assertThat(saved.widgets()).isEmpty();
        assertThat(saved.memo()).isEqualTo("동시 메모");
        homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(null, "나중 메모"));
        assertThat(homePreferencesService.get(member, teamId).memo()).isEqualTo("나중 메모");
    }

    @Test @DisplayName("삭제 동의 중 일정 쓰기는 막고 조회와 개인 설정 변경은 허용한다")
    void freezesSharedWritesOnly() throws Exception {
        var request = event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00");
        var created = calendarEventService.create(member, teamId, request);
        teamDeletionService.createDeletionRequest(leader, teamId);
        mockMvc.perform(post("/api/teams/{id}/calendar-events", teamId).with(as(colleague)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_DELETION_IN_PROGRESS"));
        mockMvc.perform(patch("/api/calendar-events/{id}", created.id()).with(as(colleague)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(update(0, request))))
                .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/calendar-events/{id}", created.id()).with(as(colleague)).with(csrf())
                        .param("expectedVersion", "0")).andExpect(status().isConflict());
        patchPreferences(member, "{\"memo\":\"삭제 동의 중 메모\"}").andExpect(status().isOk());
        assertThat(list("2026-10-21", "2026-10-21")).hasSize(1);
    }

    @Test @DisplayName("탈퇴 시 개인 설정만 제거하고 공유 일정은 남아 다른 팀원이 관리한다")
    void cleansPrivatePreferencesOnLeaveAndStartsFreshOnRejoin() throws Exception {
        var request = event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00");
        var created = calendarEventService.create(member, teamId, request);
        homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(List.of(), "탈퇴 전"));
        teamLeaveService.leaveTeam(member, teamId, null, null);
        mockMvc.perform(delete("/api/calendar-events/{id}", created.id()).with(as(member)).with(csrf())
                        .param("expectedVersion", "0")).andExpect(status().isForbidden());
        assertThat(calendarEventService.update(colleague, created.id(), update(0, request)).authorId()).isEqualTo(member);
        teamApplicationService.decideApplication(leader, teamApplicationService.apply(member, teamId).getId(), TeamMembershipStatus.APPROVED);
        assertThat(homePreferencesService.get(member, teamId).memo()).isEmpty();
        assertThat(homePreferencesService.get(member, teamId).widgets()).hasSize(3);
    }

    @Test @DisplayName("전원 동의 팀 삭제는 일정과 개인 설정을 제거하고 재조회는404이다")
    void removesTeamHomeDataWithTeam() throws Exception {
        var created = calendarEventService.create(member, teamId, event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00"));
        homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(null, "삭제 대상"));
        var deletion = teamDeletionService.createDeletionRequest(leader, teamId).response();
        for (UUID userId : List.of(leader, member, colleague)) {
            deletion = teamDeletionService.updateDeletionConsent(userId, deletion.id(), true);
        }
        teamDeletionService.deleteTeam(leader, teamId, deletion.id(), deletion.version());
        mockMvc.perform(get("/api/teams/{id}/home-preferences/me", teamId).with(as(member))).andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/calendar-events/{id}", created.id()).with(as(member)).with(csrf())
                        .param("expectedVersion", "0")).andExpect(status().isNotFound());
    }

    @Test @DisplayName("1인 팀도 일정을 작성하고 설정을 저장할 수 있다")
    void permitsSingleMemberTeamHome() {
        long oneMemberTeam = teamService.createTeam(pendingAfterCancellation(), spaceId, "1인 팀").id();
        calendarEventService.create(pending, oneMemberTeam, event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00"));
        assertThat(homePreferencesService.update(pending, oneMemberTeam, new UpdateHomePreferencesRequest(null, "1인 팀"))
                .memo()).isEqualTo("1인 팀");
    }

    @Test @DisplayName("MID 구성 고정과 FINAL 마감 이후에도 일정과 개인 설정을 변경한다")
    void keepsTeamHomeAvailableAfterEvaluationDeadlines() {
        var mid = evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.MID,
                now().plusDays(2), now().plusDays(3)));
        var finalRound = evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL,
                now().plusDays(4), now().plusDays(5)));
        when(clock.instant()).thenReturn(NOW.plusSeconds(2 * 86400));
        processSchedulesAndGetRound(manager, mid.id());
        var request = event("single", "2026-10-30T10:00:00", "2026-10-30T11:00:00");
        var created = calendarEventService.create(member, teamId, request);
        when(clock.instant()).thenReturn(NOW.plusSeconds(4 * 86400));
        processSchedulesAndGetRound(manager, finalRound.id());
        when(clock.instant()).thenReturn(NOW.plusSeconds(6 * 86400));
        var revised = calendarEventService.update(colleague, created.id(), update(0, request));
        calendarEventService.delete(member, revised.id(), revised.version());
        assertThat(homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(null, "마감 후 메모"))
                .memo()).isEqualTo("마감 후 메모");
    }

    @Test @DisplayName("텍스트와 다중 날짜의 길이·누락·중복 경계를 검증한다")
    void validatesTextAndScheduleLimits() throws Exception {
        var base = event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00");
        for (var change : List.of(Map.of("title", "가".repeat(81)), Map.of("notes", "가".repeat(1001)),
                Map.of("schedule", Map.of("mode", "multiple", "dates", List.of("2026-10-21", "2026-10-21"))),
                Map.of("schedule", Map.of("mode", "repeat", "frequency", "weekly", "weekdays", List.of())),
                Map.of("endAt", "2026-10-22T11:00:01"))) {
            var payload = jsonMapper.valueToTree(base);
            ((ObjectNode) payload).setAll(
                    (ObjectNode) jsonMapper.valueToTree(change));
            mockMvc.perform(post("/api/teams/{id}/calendar-events", teamId).with(as(member)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(payload)))
                    .andExpect(status().isBadRequest());
        }
        patchPreferences(member, jsonMapper.writeValueAsString(Map.of("memo", "가".repeat(3001))))
                .andExpect(status().isBadRequest());
        var withoutNotes = (ObjectNode) jsonMapper.valueToTree(base);
        withoutNotes.remove("notes");
        mockMvc.perform(post("/api/teams/{id}/calendar-events", teamId).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(withoutNotes)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.notes").value(""));
        mockMvc.perform(delete("/api/calendar-events/{id}", 1).with(as(member)).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    @Test @DisplayName("개인 설정 저장과 탈퇴가 경합해도 재가입 시 설정이 되살아나지 않는다")
    void serializesPreferenceWritesWithLeave() throws Exception {
        var outcomes = concurrently(() -> {
            try {
                homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(null, "탈퇴 경합"));
                return "saved";
            } catch (ApiException exception) { return exception.getCode(); }
        }, () -> { teamLeaveService.leaveTeam(member, teamId, null, null); return "left"; });
        assertThat(outcomes).contains("left");
        assertThat(outcomes.stream().filter(value -> !value.equals("left"))).allMatch(value ->
                value.equals("saved") || value.equals("FORBIDDEN"));
        teamApplicationService.decideApplication(leader, teamApplicationService.apply(member, teamId).getId(), TeamMembershipStatus.APPROVED);
        assertThat(homePreferencesService.get(member, teamId).memo()).isEmpty();
    }

    @Test @DisplayName("같은 날짜 일정도 다섯 개로 자르지 않고 시작·ID 순서로 반환한다")
    void returnsEveryMatchingEventInStableOrder() {
        var later = calendarEventService.create(member, teamId, event("single", "2026-10-21T11:00:00", "2026-10-21T12:00:00"));
        var earlierIds = new ArrayList<Long>();
        for (int index = 0; index < 6; index++) earlierIds.add(calendarEventService.create(member, teamId,
                event("single", "2026-10-21T10:00:00", "2026-10-21T11:00:00")).id());
        var expected = new ArrayList<>(earlierIds);
        expected.add(later.id());
        assertThat(list("2026-10-21", "2026-10-21")).extracting(CalendarEventResponse::id).containsExactlyElementsOf(expected);
    }

    @Test @DisplayName("매월 1일 오전8시 반복은 한국 달력의 다음 달1일에 발생한다")
    void repeatsOnTheKoreanFirstDayOfEveryMonth() throws Exception {
        var created = calendarEventService.create(member, teamId, request("2026-10-01T08:00:00", "2026-10-01T09:00:00", false,
                new CalendarSchedule("repeat", null, "monthly", null, null)));
        assertThat(list("2026-10-31", "2026-10-31")).isEmpty();
        assertThat(list("2026-11-01", "2026-11-01")).extracting(CalendarEventResponse::id).containsExactly(created.id());
        mockMvc.perform(get("/api/teams/{id}/calendar-events", teamId).with(as(colleague))
                        .param("from", "2026-11-01").param("to", "2026-11-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].startAt").value("2026-10-01T08:00:00"));
    }

    @Test @DisplayName("한국 자정의 종일 일정은 선택한 날짜만 포함하며 다음날에는 조회되지 않는다")
    void acceptsKoreanMidnightAllDaySchedules() throws Exception {
        var body = request("2026-10-21T00:00:00", "2026-10-22T00:00:00", true,
                new CalendarSchedule("single", null, null, null, null));
        mockMvc.perform(post("/api/teams/{id}/calendar-events", teamId).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(body)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.startAt").value("2026-10-21T00:00:00"))
                .andExpect(jsonPath("$.endAt").value("2026-10-22T00:00:00"));
        assertThat(list("2026-10-21", "2026-10-21")).hasSize(1);
        assertThat(list("2026-10-22", "2026-10-22")).isEmpty();
    }

    private UUID pendingAfterCancellation() {
        teamApplicationService.cancelApplication(pending, teamId);
        return pending;
    }

    private ResultActions patchPreferences(UUID userId, String payload) throws Exception {
        return mockMvc.perform(patch("/api/teams/{id}/home-preferences/me", teamId).with(as(userId)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(payload));
    }

    private String editResult(UUID userId, Long eventId, UpdateCalendarEventRequest request) {
        try { calendarEventService.update(userId, eventId, request); return "updated"; }
        catch (ApiException exception) { return exception.getCode(); }
    }

    @SafeVarargs
    private <T> List<T> concurrently(Callable<T>... operations) throws Exception {
        var executor = Executors.newFixedThreadPool(operations.length);
        var ready = new CountDownLatch(operations.length);
        var start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<T>>();
            for (var operation : operations) futures.add(executor.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("동시 요청 시작 실패");
                return operation.call();
            }));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var results = new ArrayList<T>();
            for (var future : futures) results.add(future.get(10, TimeUnit.SECONDS));
            return results;
        } finally { executor.shutdownNow(); }
    }

    private List<CalendarEventResponse> list(String from, String to) {
        return calendarEventService.getEvents(colleague, teamId, LocalDate.parse(from), LocalDate.parse(to));
    }

    private CalendarEventRequest event(String mode, String start, String end) {
        return request(start, end, false, new CalendarSchedule(mode, null, null, null, null));
    }

    private CalendarEventRequest request(String start, String end, boolean allDay, CalendarSchedule schedule) {
        return new CalendarEventRequest(" 공유 일정 ", "meeting", "", allDay,
                LocalDateTime.parse(start), LocalDateTime.parse(end), schedule);
    }

    private UpdateCalendarEventRequest update(long version, CalendarEventRequest request) {
        return new UpdateCalendarEventRequest(version, request.getTitle(), request.getKind(), request.getNotes(),
                request.getAllDay(), request.getStartAt(), request.getEndAt(), request.getSchedule());
    }

    private UUID user() {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", "팀 홈 사용자")).id();
    }

    private LocalDateTime now() { return LocalDateTime.ofInstant(NOW, ZoneOffset.ofHours(9)); }
    private RequestPostProcessor as(UUID userId) {
        return authentication(new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of()));
    }
}
