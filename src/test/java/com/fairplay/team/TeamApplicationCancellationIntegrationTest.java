package com.fairplay.team;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.oauth.GoogleOAuthClient;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.io.ByteArrayInputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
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
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class TeamApplicationCancellationIntegrationTest extends PostgresIntegrationTest {
    private static final Instant START = Instant.parse("2026-10-20T03:00:00Z");

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired TaskCommandService taskCommandService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @MockitoBean Clock clock;
    @MockitoBean GoogleOAuthClient googleOAuthClient;
    @LocalServerPort int port;

    UUID manager;
    UUID leader;
    UUID member;
    UUID applicant;
    Long spaceId;
    Long teamId;
    Long applicationId;

    @BeforeEach
    void prepareApplications() {
        when(clock.instant()).thenReturn(START);
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        manager = user();
        leader = user();
        member = user();
        applicant = user();
        var space = spaceService.createSpace(manager, "신청 취소 계약", null, now().plusDays(1), now().plusDays(20));
        spaceId = space.getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, now().minusHours(1), now().plusHours(1), space.getVersion());
        for (UUID userId : List.of(leader, member, applicant)) {
            spaceMembershipRepository.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER));
        }
        teamId = teamService.createTeam(leader, spaceId, "신청 취소 팀").id();
        teamApplicationService.decideApplication(leader, teamApplicationService.apply(member, teamId).getId(), TeamMembershipStatus.APPROVED);
        applicationId = teamApplicationService.apply(applicant, teamId).getId();
    }

    @Test
    @DisplayName("본인 PENDING만 완전삭제하고 상세·목록·관리자 대기 집계는 다음 조회에 반영한다")
    void cancelsOwnPendingApplicationAndRefreshesReadModels() throws Exception {
        Long otherTeamId = teamService.createTeam(manager, spaceId, "다른 팀").id();
        UUID otherTeamApplicant = user();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, otherTeamApplicant, SpaceMemberRole.USER));
        Long otherTeamApplication = teamApplicationService.apply(otherTeamApplicant, otherTeamId).getId();
        UUID otherApplicant = user();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, otherApplicant, SpaceMemberRole.USER));
        Long otherApplication = teamApplicationService.apply(otherApplicant, teamId).getId();
        List<Map<String, Object>> approvedBefore = approvedMemberships();
        JsonNode before = dashboard();
        assertThat(before.get("pendingApplications").asInt()).isEqualTo(3);

        cancel(applicant);

        assertThat(teamMembershipRepository.findById(applicationId)).isEmpty();
        assertThat(teamMembershipRepository.findById(otherApplication)).isPresent();
        assertThat(teamMembershipRepository.findById(otherTeamApplication)).isPresent();
        assertThat(approvedMemberships()).isEqualTo(approvedBefore);
        mockMvc.perform(get("/api/teams/{id}", teamId).with(as(applicant)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myMembershipStatus").isEmpty())
                .andExpect(jsonPath("$.canApply").value(true));
        mockMvc.perform(get("/api/teams/{id}/applications", teamId).with(as(leader)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(otherApplication));
        JsonNode after = dashboard();
        assertThat(after.get("pendingApplications").asInt()).isEqualTo(2);
        for (JsonNode team : after.get("teams")) {
            assertThat(team.get("pendingApplications").asInt()).isEqualTo(1);
        }
        assertThat(after.get("unassignedCount")).isEqualTo(before.get("unassignedCount"));
        mockMvc.perform(delete(path()).with(as(applicant)).with(csrf().asHeader()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("APPLICATION_NOT_FOUND"));
    }

    @Test
    @DisplayName("승인·거절된 신청의 취소는409이며 상태·소속·요청 시각을 보존한다")
    void preservesDecidedApplications() throws Exception {
        teamApplicationService.decideApplication(leader, applicationId, TeamMembershipStatus.REJECTED);
        List<Map<String, Object>> before = jdbcTemplate.queryForList("SELECT * FROM team_memberships ORDER BY id");
        for (UUID userId : List.of(leader, member, applicant)) {
            mockMvc.perform(delete(path()).with(as(userId)).with(csrf().asHeader()))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_ALREADY_DECIDED"));
        }
        assertThat(jdbcTemplate.queryForList("SELECT * FROM team_memberships ORDER BY id")).isEqualTo(before);
    }

    @Test
    @DisplayName("리더·관리자·타인은 다른 신청을 취소하지 못하고 관리자의 본인 신청은 취소할 수 있다")
    void targetsOnlyTheSessionUser() throws Exception {
        UUID spaceUser = user();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, spaceUser, SpaceMemberRole.USER));
        for (UUID userId : List.of(manager, spaceUser)) {
            mockMvc.perform(delete(path()).with(as(userId)).with(csrf().asHeader()))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("APPLICATION_NOT_FOUND"));
        }
        mockMvc.perform(delete(path()).with(as(leader)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_ALREADY_DECIDED"));
        Long managerApplication = teamApplicationService.apply(manager, teamId).getId();
        cancel(manager);
        assertThat(teamMembershipRepository.findById(managerApplication)).isEmpty();
        assertThat(teamMembershipRepository.findById(applicationId)).isPresent();
    }

    @Test
    @DisplayName("팀 없음·스페이스 외부·본인 신청 없음을 순서대로 구분하고 세션·CSRF를 요구한다")
    void checksExistenceMembershipAndSecurity() throws Exception {
        UUID outsider = user();
        mockMvc.perform(delete("/api/teams/{id}/applications/me", Long.MAX_VALUE).with(as(outsider)).with(csrf().asHeader()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mockMvc.perform(delete(path()).with(as(outsider)).with(csrf().asHeader()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(delete(path()).with(csrf().asHeader()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(delete(path()).with(as(applicant)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        mockMvc.perform(delete(path()).with(as(applicant)).with(csrf().asHeader().useInvalidToken()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        assertThat(teamMembershipRepository.findById(applicationId)).isPresent();
    }

    @Test
    @DisplayName("잘못된 팀 ID를 거절하고 신청을 보존한다")
    void rejectsInvalidTeamId() throws Exception {
        for (String invalidId : List.of("0", "-1", "abc", "9223372036854775808")) {
            mockMvc.perform(delete("/api/teams/" + invalidId + "/applications/me").with(as(applicant)).with(csrf().asHeader()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(teamMembershipRepository.findById(applicationId)).isPresent();
    }

    @Test
    @DisplayName("추가 본문·쿼리를 무시하고 경로의 팀과 세션 사용자 본인의 신청만 취소한다")
    void ignoresExtraInputAndCancelsOnlySessionUsersApplication() throws Exception {
        UUID otherApplicant = user();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, otherApplicant, SpaceMemberRole.USER));
        Long otherApplication = teamApplicationService.apply(otherApplicant, teamId).getId();

        mockMvc.perform(delete(path() + "?userId=" + member + "&applicationId=" + otherApplication + "&expectedVersion=invalid")
                        .with(as(applicant)).with(csrf().asHeader()).contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("userId", otherApplicant, "applicationId", otherApplication))))
                .andExpect(status().isNoContent()).andExpect(content().string(""));

        assertThat(teamMembershipRepository.findById(applicationId)).isEmpty();
        assertThat(teamMembershipRepository.findById(otherApplication).orElseThrow().getStatus()).isEqualTo(TeamMembershipStatus.PENDING);
        assertThat(teamMembershipRepository.findByTeamIdAndUserId(teamId, member).orElseThrow().getStatus())
                .isEqualTo(TeamMembershipStatus.APPROVED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOT_CONFIGURED", "SCHEDULED", "CLOSED"})
    @DisplayName("팀 생성 기간 밖에서도 기존 팀에 재신청하고 승인할 수 있다")
    void allowsJoiningOutsideBuildingPeriod(String periodStatus) throws Exception {
        LocalDateTime opensAt = periodStatus.equals("NOT_CONFIGURED") ? null
                : periodStatus.equals("SCHEDULED") ? now().plusHours(1) : now().minusHours(2);
        LocalDateTime closesAt = periodStatus.equals("NOT_CONFIGURED") ? null
                : periodStatus.equals("SCHEDULED") ? now().plusHours(2) : now().minusHours(1);
        jdbcTemplate.update("UPDATE spaces SET team_building_opens_at=?,team_building_closes_at=? WHERE id=?", opensAt, closesAt, spaceId);

        cancel(applicant);

        assertThat(teamService.getTeamDetail(applicant, teamId).myMembershipStatus()).isNull();
        assertThat(teamService.getTeamDetail(applicant, teamId).canApply()).isTrue();
        var reapplied = teamApplicationService.apply(applicant, teamId);
        mockMvc.perform(get("/api/teams/{id}/applications", teamId).with(as(leader)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].canApprove").value(true));
        assertThat(teamApplicationService.decideApplication(leader, reapplied.getId(), TeamMembershipStatus.APPROVED).getStatus())
                .isEqualTo(TeamMembershipStatus.APPROVED);
    }

    @Test
    @DisplayName("취소 후 기간 내 재신청은 새 ID와 요청 시각으로 대기하며 결정 시각은 비어 있다")
    void createsNewApplicationWhenReapplying() throws Exception {
        LocalDateTime requestedAt = teamMembershipRepository.findById(applicationId).orElseThrow().getRequestedAt();
        cancel(applicant);
        when(clock.instant()).thenReturn(START.plusSeconds(60));

        var reapplied = teamApplicationService.apply(applicant, teamId);

        assertThat(reapplied.getId()).isNotEqualTo(applicationId);
        assertThat(reapplied.getStatus()).isEqualTo(TeamMembershipStatus.PENDING);
        assertThat(reapplied.getRequestedAt()).isAfter(requestedAt);
        assertThat(reapplied.getDecidedAt()).isNull();
    }

    @Test
    @DisplayName("대기 신청이 있으면 다른 팀 신청과 팀 생성을409로 차단하고 취소 후 다른 팀에 신청할 수 있다")
    void requiresCancellationBeforeApplyingToAnotherTeam() throws Exception {
        Long secondTeam = teamService.createTeam(manager, spaceId, "다른 팀").id();
        mockMvc.perform(get("/api/teams/{id}", secondTeam).with(as(applicant)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.myMembershipStatus").isEmpty())
                .andExpect(jsonPath("$.canApply").value(false));
        mockMvc.perform(post("/api/teams/{id}/applications", secondTeam).with(as(applicant)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_CONFLICT"));
        mockMvc.perform(post("/api/spaces/{id}/teams", spaceId).with(as(applicant)).with(csrf().asHeader())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"새 팀\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_CONFLICT"));
        assertThat(teamMembershipRepository.findById(applicationId).orElseThrow().getStatus()).isEqualTo(TeamMembershipStatus.PENDING);
        assertThat(teamMembershipRepository.findByTeamIdAndUserId(secondTeam, applicant)).isEmpty();

        cancel(applicant);

        mockMvc.perform(get("/api/teams/{id}", secondTeam).with(as(applicant)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canApply").value(true));
        mockMvc.perform(post("/api/teams/{id}/applications", secondTeam).with(as(applicant)).with(csrf().asHeader()))
                .andExpect(status().isNoContent());
        assertThat(teamService.getTeamDetail(applicant, secondTeam).myMembershipStatus())
                .isEqualTo(TeamMembershipStatus.PENDING);
        assertThat(teamService.getTeamDetail(applicant, teamId).canApply()).isFalse();
    }

    @Test
    @DisplayName("다른 팀에 대기 신청이 있으면 거절된 신청의 재신청도 차단하고 기존 거절 정보를 유지한다")
    void blocksReapplicationUntilPendingApplicationIsCancelled() throws Exception {
        Long secondTeam = teamService.createTeam(manager, spaceId, "다른 팀").id();
        teamApplicationService.decideApplication(leader, applicationId, TeamMembershipStatus.REJECTED);
        var rejectedBefore = jdbcTemplate.queryForList("SELECT * FROM team_memberships WHERE id=?", applicationId);
        teamApplicationService.apply(applicant, secondTeam);

        mockMvc.perform(post("/api/teams/{id}/applications", teamId).with(as(applicant)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_CONFLICT"));

        assertThat(jdbcTemplate.queryForList("SELECT * FROM team_memberships WHERE id=?", applicationId)).isEqualTo(rejectedBefore);
        assertThat(teamService.getTeamDetail(applicant, teamId).canApply()).isFalse();
        teamApplicationService.cancelApplication(applicant, secondTeam);
        var reapplied = teamApplicationService.apply(applicant, teamId);
        assertThat(reapplied.getId()).isEqualTo(applicationId);
        assertThat(reapplied.getStatus()).isEqualTo(TeamMembershipStatus.PENDING);
        assertThat(reapplied.getDecidedAt()).isNull();
    }

    @Test
    @DisplayName("대기 신청을 취소한 뒤 팀 생성은 가능하며 생성 후에는 다른 팀 신청을 차단한다")
    void allowsTeamCreationAfterCancellation() throws Exception {
        cancel(applicant);

        var created = teamService.createTeam(applicant, spaceId, "직접 만든 팀");

        assertThat(created.myMembershipStatus()).isEqualTo(TeamMembershipStatus.APPROVED);
        assertThat(outcome(() -> teamApplicationService.apply(applicant, teamId))).isEqualTo("ALREADY_TEAM_MEMBER");
        assertThat(teamService.getTeamDetail(applicant, teamId).canApply()).isFalse();
    }

    @Test
    @DisplayName("스페이스가 다르면 각각 신청할 수 있고 한쪽 취소는 다른 스페이스의 신청을 유지한다")
    void keepsApplicationsIndependentAcrossSpaces() throws Exception {
        var otherSpace = spaceService.createSpace(manager, "다른 스페이스", null, now().plusDays(1), now().plusDays(20));
        spaceService.updateTeamBuildingPeriod(manager, otherSpace.getId(), now().minusHours(1), now().plusHours(1), otherSpace.getVersion());
        spaceMembershipRepository.save(new SpaceMembership(otherSpace.getId(), applicant, SpaceMemberRole.USER));
        Long otherTeam = teamService.createTeam(manager, otherSpace.getId(), "다른 스페이스 팀").id();
        Long otherApplication = teamApplicationService.apply(applicant, otherTeam).getId();

        cancel(applicant);

        assertThat(teamMembershipRepository.findById(otherApplication).orElseThrow().getStatus()).isEqualTo(TeamMembershipStatus.PENDING);
        assertThat(teamService.getTeamDetail(applicant, teamId).canApply()).isTrue();
        assertThat(teamService.getTeamDetail(applicant, otherTeam).canApply()).isFalse();
    }

    @Test
    @DisplayName("취소 확정을 기다리던 다른 팀 신청은 잠금 해제 후 새 대기 신청 하나로 생성된다")
    void appliesToAnotherTeamAfterConcurrentCancellation() throws Exception {
        Long secondTeam = teamService.createTeam(manager, spaceId, "다른 팀").id();

        String result = commitFirstThenRun(() -> teamApplicationService.cancelApplication(applicant, teamId),
                () -> teamApplicationService.apply(applicant, secondTeam));

        assertThat(result).isEqualTo("OK");
        assertThat(teamMembershipRepository.findById(applicationId)).isEmpty();
        assertThat(teamMembershipRepository.findByTeamIdAndUserId(secondTeam, applicant).orElseThrow().getStatus())
                .isEqualTo(TeamMembershipStatus.PENDING);
    }

    @Test
    @DisplayName("MID 구성 확정·FINAL 마감 후에도 취소하며 고정 참여자·작업·산출물·팀 구성을 보존한다")
    void cancelsAfterMidAndFinalWithoutChangingProjectData() throws Exception {
        teamApplicationService.apply(manager, teamId);
        createWork();
        var mid = evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.MID,
                now().plusHours(2), now().plusHours(3)));
        var finalRound = evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL,
                now().plusHours(4), now().plusHours(5)));
        when(clock.instant()).thenReturn(mid.opensAt().toInstant(ZoneOffset.ofHours(9)));
        processSchedulesAndGetRound(manager, mid.id());
        Map<String, List<Map<String, Object>>> beforeMidCancellation = preservedData();

        cancel(applicant);

        assertThat(preservedData()).isEqualTo(beforeMidCancellation);
        assertThat(teamService.getTeamDetail(applicant, teamId).canApply()).isFalse();
        assertThat(outcome(() -> teamApplicationService.apply(applicant, teamId))).isEqualTo("MEMBERSHIP_LOCKED");
        when(clock.instant()).thenReturn(finalRound.opensAt().toInstant(ZoneOffset.ofHours(9)));
        processSchedulesAndGetRound(manager, finalRound.id());
        when(clock.instant()).thenReturn(finalRound.closesAt().toInstant(ZoneOffset.ofHours(9)));
        Map<String, List<Map<String, Object>>> beforeFinalCancellation = preservedData();

        cancel(manager);

        assertThat(preservedData()).isEqualTo(beforeFinalCancellation);
        assertThat(teamService.getTeamDetail(manager, teamId).canApply()).isFalse();
    }

    @Test
    @DisplayName("팀 삭제 전원 동의 중에도 대기 신청만 취소하고 기존 동의와 삭제 가능 상태를 유지한다")
    void preservesTeamDeletionConsent() throws Exception {
        createWork();
        var request = teamDeletionService.createDeletionRequest(leader, teamId).response();
        teamDeletionService.updateDeletionConsent(leader, request.id(), true);
        teamDeletionService.updateDeletionConsent(member, request.id(), true);
        var ready = teamDeletionService.getDeletionRequest(leader, teamId);
        assertThat(ready.canDelete()).isTrue();
        Map<String, List<Map<String, Object>>> before = preservedData();

        cancel(applicant);

        assertThat(preservedData()).isEqualTo(before);
        assertThat(teamDeletionService.getDeletionRequest(leader, teamId)).isEqualTo(ready);
    }

    @ParameterizedTest
    @EnumSource(value = TeamMembershipStatus.class, names = {"APPROVED", "REJECTED"})
    @DisplayName("취소가 먼저 확정되면 대기하던 승인·거절은404이고 승인 소속이 생기지 않는다")
    void cancellationWinsOverDecision(TeamMembershipStatus decision) throws Exception {
        String result = commitFirstThenRun(() -> teamApplicationService.cancelApplication(applicant, teamId),
                () -> teamApplicationService.decideApplication(leader, applicationId, decision));

        assertThat(result).isEqualTo("APPLICATION_NOT_FOUND");
        assertThat(teamMembershipRepository.findById(applicationId)).isEmpty();
        assertThat(teamMembershipRepository.countByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED)).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(value = TeamMembershipStatus.class, names = {"APPROVED", "REJECTED"})
    @DisplayName("승인·거절이 먼저 확정되면 취소는409이며 결정된 소속을 보존한다")
    void decisionWinsOverCancellation(TeamMembershipStatus decision) throws Exception {
        String result = commitFirstThenRun(() -> teamApplicationService.decideApplication(leader, applicationId, decision),
                () -> teamApplicationService.cancelApplication(applicant, teamId));

        assertThat(result).isEqualTo("APPLICATION_ALREADY_DECIDED");
        assertThat(teamMembershipRepository.findById(applicationId).orElseThrow().getStatus()).isEqualTo(decision);
        assertThat(teamMembershipRepository.countByTeamIdAndStatus(teamId, TeamMembershipStatus.APPROVED))
                .isEqualTo(decision == TeamMembershipStatus.APPROVED ? 3 : 2);
    }

    @Test
    @DisplayName("동시 취소는 한 요청만 성공하고 나머지는404로 처리한다")
    void serializesConcurrentCancellations() throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<String> cancellation = () -> {
            start.await(10, TimeUnit.SECONDS);
            return outcome(() -> teamApplicationService.cancelApplication(applicant, teamId));
        };
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(cancellation);
            var second = executor.submit(cancellation);
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("OK", "APPLICATION_NOT_FOUND");
        } finally {
            executor.shutdownNow();
        }
        assertThat(teamMembershipRepository.findById(applicationId)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("팀 삭제와 취소가 경합하면 먼저 확정된 결과에 맞게 성공 또는 팀 없음으로 처리한다")
    void serializesTeamDeletionAndCancellation(boolean deletionFirst) throws Exception {
        var request = teamDeletionService.createDeletionRequest(leader, teamId).response();
        teamDeletionService.updateDeletionConsent(leader, request.id(), true);
        var ready = teamDeletionService.updateDeletionConsent(member, request.id(), true);
        Runnable deletion = () -> teamDeletionService.deleteTeam(leader, teamId, ready.id(), ready.version());
        Runnable cancellation = () -> teamApplicationService.cancelApplication(applicant, teamId);

        String result = deletionFirst ? commitFirstThenRun(deletion, cancellation)
                : commitFirstThenRun(cancellation, deletion);

        assertThat(result).isEqualTo(deletionFirst ? "TEAM_NOT_FOUND" : "OK");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM teams WHERE id=?", Long.class, teamId)).isZero();
        assertThat(teamMembershipRepository.findById(applicationId)).isEmpty();
    }

    @Test
    @DisplayName("실제 HTTP 세션과 CSRF로 추가 본문을 무시하고 신청·취소·재신청을 처리한다")
    void runsCancellationOverHttpWithSessionAndCsrf() throws Exception {
        String identity = UUID.randomUUID().toString();
        when(googleOAuthClient.authenticate("cancel-login")).thenReturn(new GoogleIdentity(identity, identity + "@example.com", "HTTP 신청자"));
        HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5)).build();
        String token = jsonMapper.readTree(http(client, "GET", "/api/auth/csrf", null, null, 200).body()).get("token").asText();
        JsonNode login = jsonMapper.readTree(http(client, "POST", "/api/auth/google", "{\"code\":\"cancel-login\"}", token, 200).body());
        token = jsonMapper.readTree(http(client, "GET", "/api/auth/csrf", null, null, 200).body()).get("token").asText();
        UUID httpUser = UUID.fromString(login.get("id").asText());
        spaceMembershipRepository.save(new SpaceMembership(spaceId, httpUser, SpaceMemberRole.USER));
        String applicationsPath = "/api/teams/" + teamId + "/applications";
        assertThat(http(client, "POST", applicationsPath, null, token, 204).body()).isEmpty();
        Long firstApplicationId = teamMembershipRepository.findByTeamIdAndUserId(teamId, httpUser).orElseThrow().getId();
        http(client, "DELETE", path(), null, null, 403);

        HttpRequest chunked = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path()))
                .timeout(Duration.ofSeconds(10)).header("X-CSRF-TOKEN", token).header("Content-Type", "application/json")
                .method("DELETE", HttpRequest.BodyPublishers.ofInputStream(
                        () -> new ByteArrayInputStream("ignored payload".getBytes(StandardCharsets.UTF_8)))).build();
        HttpResponse<String> cancelled = client.send(chunked, HttpResponse.BodyHandlers.ofString());
        assertThat(cancelled.statusCode()).isEqualTo(204);
        assertThat(cancelled.body()).isEmpty();
        http(client, "DELETE", path(), null, token, 404);
        JsonNode detail = jsonMapper.readTree(http(client, "GET", "/api/teams/" + teamId, null, null, 200).body());
        assertThat(detail.get("myMembershipStatus").isNull()).isTrue();
        assertThat(detail.get("canApply").asBoolean()).isTrue();
        assertThat(http(client, "POST", applicationsPath, null, token, 204).body()).isEmpty();
        TeamMembership reapplied = teamMembershipRepository.findByTeamIdAndUserId(teamId, httpUser).orElseThrow();
        assertThat(reapplied.getId()).isNotEqualTo(firstApplicationId);
        assertThat(reapplied.getStatus()).isEqualTo(TeamMembershipStatus.PENDING);
        assertThat(reapplied.getDecidedAt()).isNull();
        assertThat(http(client, "DELETE", path(), null, token, 204).body()).isEmpty();
        http(client, "POST", "/api/auth/logout", null, token, 204);
    }

    private HttpResponse<String> http(HttpClient client, String method, String path, String body, String token, int expectedStatus)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) request.header("X-CSRF-TOKEN", token);
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(method + " " + path + ": " + response.body()).isEqualTo(expectedStatus);
        return response;
    }

    private String commitFirstThenRun(Runnable first, Runnable second) throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger waitingBackend = new AtomicInteger();
        try {
            var waiting = new TransactionTemplate(platformTransactionManager).execute(transaction -> {
                first.run();
                var future = executor.submit(() -> outcome(() ->
                        new TransactionTemplate(platformTransactionManager).executeWithoutResult(waitingTransaction -> {
                            waitingBackend.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                            started.countDown();
                            second.run();
                        })));
                try {
                    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
                await().atMost(Duration.ofSeconds(5)).until(() -> Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                        "SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, waitingBackend.get())));
                return future;
            });
            return waiting.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    private void createWork() {
        var task = taskCommandService.createTask(member, teamId, new CreateTaskRequest("분석 보고서", "설문 결과를 정리합니다.", 30,
                now(), now().plusDays(1), List.of(new TaskAssigneeRequest(member, 100))));
        deliverableCommandService.createTextDeliverable(member, teamId, new CreateDeliverableRequest(task.id(), "분석 결과", null, "정리한 설문 결과"));
    }

    private Map<String, List<Map<String, Object>>> preservedData() {
        return Map.of("spaces", jdbcTemplate.queryForList("SELECT * FROM spaces ORDER BY id"),
                "teams", jdbcTemplate.queryForList("SELECT * FROM teams ORDER BY id"),
                "approved", approvedMemberships(),
                "participants", jdbcTemplate.queryForList("SELECT * FROM evaluation_round_participants ORDER BY id"),
                "tasks", jdbcTemplate.queryForList("SELECT * FROM tasks ORDER BY id"),
                "deliverables", jdbcTemplate.queryForList("SELECT * FROM deliverables ORDER BY id"),
                "requests", jdbcTemplate.queryForList("SELECT * FROM team_deletion_requests ORDER BY id"),
                "consents", jdbcTemplate.queryForList("SELECT * FROM team_deletion_consents ORDER BY request_id,user_id"));
    }

    private List<Map<String, Object>> approvedMemberships() {
        return jdbcTemplate.queryForList("SELECT * FROM team_memberships WHERE status='APPROVED' ORDER BY id");
    }

    private JsonNode dashboard() throws Exception {
        String json = mockMvc.perform(get("/api/spaces/{id}/manager-dashboard", spaceId).with(as(manager)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(json);
    }

    private void cancel(UUID userId) throws Exception {
        mockMvc.perform(delete(path()).with(as(userId)).with(csrf().asHeader()))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
    }

    private String path() {
        return "/api/teams/" + teamId + "/applications/me";
    }

    private UUID user() {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject + "@example.com", "회원")).id();
    }

    private RequestPostProcessor as(UUID userId) {
        return authentication(new UsernamePasswordAuthenticationToken(userId, null, List.of()));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private String outcome(Runnable action) {
        try {
            action.run();
            return "OK";
        } catch (ApiException failure) {
            return failure.getCode();
        }
    }
}
