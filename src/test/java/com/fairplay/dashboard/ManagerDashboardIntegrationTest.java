package com.fairplay.dashboard;

import com.fairplay.report.entity.ReportWeights;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.dashboard.dto.ManagerDashboardResponse;
import com.fairplay.dashboard.dto.ManagerMemberOverview;
import com.fairplay.dashboard.dto.ManagerTeamOverview;
import com.fairplay.dashboard.service.ManagerDashboardService;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.report.entity.ContributionReport;
import com.fairplay.report.entity.ReportSnapshot;
import com.fairplay.report.repository.ContributionReportRepository;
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
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class ManagerDashboardIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-14T07:00:00Z");
    private static final LocalDateTime AS_OF = LocalDateTime.ofInstant(NOW, ZoneOffset.ofHours(9));

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary Clock testClock() { return Clock.fixed(NOW, ZoneOffset.ofHours(9)); }
    }

    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TaskCommandService taskCommandService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired ManagerDashboardService managerDashboardService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired ContributionReportRepository contributionReportRepository;

    private record Fixture(UUID manager, UUID leader, UUID member, UUID colleague, Long spaceId, Long teamId) {}

    @Test @DisplayName("대시보드 MID·FINAL은 마감 직전 OPEN·정각부터 CLOSED를 표시하며 회차와 제출 집계를 바꾸지 않는다")
    void displaysRoundDeadlineUsingDashboardAsOf() throws Exception {
        for (EvaluationRoundType type : EvaluationRoundType.values()) {
            Fixture fixture = fixture();
            jdbcTemplate.update("UPDATE spaces SET team_building_opens_at=?, team_building_closes_at=?, membership_locked_at=? WHERE id=?",
                    AS_OF.minusDays(4), AS_OF.minusDays(3),
                    type == EvaluationRoundType.MID ? AS_OF.minusHours(1) : AS_OF.minusDays(2), fixture.spaceId());
            if (type == EvaluationRoundType.FINAL) {
                long midId = storedRound(fixture, EvaluationRoundType.MID, "CLOSED", AS_OF.minusDays(2), AS_OF.minusDays(1));
                jdbcTemplate.update("INSERT INTO evaluation_round_participants(round_id,user_id,team_id) SELECT ?,user_id,team_id FROM team_memberships WHERE team_id=? AND status='APPROVED'",
                        midId, fixture.teamId());
            }
            long roundId = storedRound(fixture, type, "OPEN", AS_OF.minusHours(1), AS_OF.plusHours(1));
            jdbcTemplate.update("INSERT INTO evaluation_round_participants(round_id,user_id,team_id) SELECT ?,user_id,team_id FROM team_memberships WHERE team_id=? AND status='APPROVED'",
                    roundId, fixture.teamId());
            jdbcTemplate.update("UPDATE evaluation_round_participants SET submitted_at=? WHERE round_id=? AND user_id=?",
                    AS_OF.minusMinutes(1), roundId, fixture.leader());
            List<Map<String, Object>> participants = jdbcTemplate.queryForList("SELECT * FROM evaluation_round_participants ORDER BY id");

            for (int offset : List.of(1, 0, -1)) {
                jdbcTemplate.update("UPDATE evaluation_rounds SET closes_at=? WHERE id=?", AS_OF.plusNanos(offset * 1000L), roundId);
                List<Map<String, Object>> before = jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds ORDER BY id");
                JsonNode result = httpDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());
                JsonNode round = StreamSupport.stream(result.get("missingPeerSubmissions").spliterator(), false)
                        .filter(value -> value.get("roundId").asLong() == roundId).findFirst().orElseThrow();
                assertThat(result.get("asOf").asText()).isEqualTo("2026-10-14T16:00:00");
                assertThat(round.get("status").asText()).isEqualTo(offset > 0 ? "OPEN" : "CLOSED");
                assertSubmissionCounts(round, 3, 1, 2);
                assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds ORDER BY id")).isEqualTo(before);
                assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_round_participants ORDER BY id")).isEqualTo(participants);
            }
        }
    }

    @Test @DisplayName("기한이 지난 MID·FINAL DRAFT도 대시보드에는 예정 회차와 세 제출 건수0으로 유지한다")
    void preservesExpiredDraftRoundStatus() throws Exception {
        Fixture fixture = fixture();
        jdbcTemplate.update("UPDATE spaces SET team_building_opens_at=?, team_building_closes_at=? WHERE id=?",
                AS_OF.minusDays(4), AS_OF.minusDays(3), fixture.spaceId());
        storedRound(fixture, EvaluationRoundType.MID, "DRAFT", AS_OF.minusDays(2), AS_OF.minusDays(1));
        storedRound(fixture, EvaluationRoundType.FINAL, "DRAFT", AS_OF.minusDays(1), AS_OF.minusHours(1));
        List<Map<String, Object>> before = jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds ORDER BY id");

        JsonNode result = httpDashboard(fixture.manager(), fixture.spaceId(), null).get("missingPeerSubmissions");

        assertThat(result).hasSize(2);
        for (JsonNode round : result) {
            assertThat(round.get("status").asText()).isEqualTo("DRAFT");
            assertSubmissionCounts(round, 0, 0, 0);
        }
        assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds ORDER BY id")).isEqualTo(before);
    }

    @Test @DisplayName("관리자 GET은 CSRF 없이 객체를 반환하고 기본 members 생략·선택 팀원 포함·nullable 진행률을 지킨다")
    void returnsDashboardHttpContract() throws Exception {
        Fixture fixture = fixture();

        JsonNode all = httpDashboard(fixture.manager(), fixture.spaceId(), null);
        JsonNode selected = httpDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        assertFields(all, "spaceId", "spaceName", "teamId", "asOf", "totalTeamCount", "unassignedCount",
                "pendingApplications", "overdueTaskCount", "staleTaskCount", "teams", "missingPeerSubmissions");
        assertThat(all.get("asOf").asText()).isEqualTo("2026-10-14T16:00:00");
        assertThat(all.get("teamId").isNull()).isTrue();
        assertThat(all.get("missingPeerSubmissions").isEmpty()).isTrue();
        assertFields(all.get("teams").get(0), "teamId", "teamName", "leaderId", "leaderName", "approvedMemberCount",
                "hasMinimumMembers", "pendingApplications", "totalTaskCount", "todoTaskCount", "inProgressTaskCount",
                "revisingTaskCount", "doneTaskCount", "completionRate", "overdueTaskCount", "staleTaskCount", "deliverableCount",
                "reportId", "reportStatus");
        assertThat(all.get("teams").get(0).get("completionRate").isNull()).isTrue();
        assertThat(all.get("teams").get(0).get("reportId").isNull()).isTrue();
        assertThat(all.get("teams").get(0).get("reportStatus").isNull()).isTrue();
        JsonNode selectedTeam = selected.get("teams").get(0);
        assertThat(selectedTeam.get("reportId").isNull()).isTrue();
        assertThat(selectedTeam.get("reportStatus").isNull()).isTrue();
        assertThat(selected.get("teamId").asLong()).isEqualTo(fixture.teamId());
        assertThat(selectedTeam.get("members")).hasSize(3);
        assertFields(selectedTeam.get("members").get(0), "userId", "name", "assignedTaskCount", "todoTaskCount",
                "inProgressTaskCount", "revisingTaskCount", "doneTaskCount", "overdueTaskCount",
                "completedWorkWeight", "missingContributionDescriptionCount");
    }

    @Test @DisplayName("대시보드는 팀별 미생성·비공개·공개 리포트를 구분하고 팀 필터와 기존 집계를 유지한다")
    void returnsTeamReportStatesWithinDashboardScope() throws Exception {
        // given
        Fixture fixture = fixture();
        long done = createTask(fixture, 3, "DONE", Map.of(fixture.member(), 40, fixture.colleague(), 60));
        addStoredDeliverable(fixture, done);
        addStoredDeliverable(fixture, done);
        long publishedTeam = teamService.createTeam(addSpaceUser(fixture.spaceId(), "다른 리더"), fixture.spaceId(), "공개 팀").id();
        addMembership(fixture, addSpaceUser(fixture.spaceId(), "다른 팀원"), TeamMembershipStatus.APPROVED, publishedTeam);
        long emptyTeam = teamService.createTeam(addSpaceUser(fixture.spaceId(), "리포트 없는 리더"), fixture.spaceId(), "미생성 팀").id();
        Fixture otherSpace = fixture();
        ContributionReport unpublished = storedReport(fixture.teamId(), false);
        ContributionReport published = storedReport(publishedTeam, true);
        ContributionReport otherReport = storedReport(otherSpace.teamId(), true);
        var before = jdbcTemplate.queryForList("SELECT * FROM contribution_reports ORDER BY id");
        long activityCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class);

        // when
        JsonNode all = httpDashboard(fixture.manager(), fixture.spaceId(), null);

        // then
        assertThat(all.get("teams")).extracting(row -> row.get("teamId").asLong())
                .containsExactly(fixture.teamId(), publishedTeam, emptyTeam);
        JsonNode first = all.get("teams").get(0), second = all.get("teams").get(1), third = all.get("teams").get(2);
        assertThat(first.get("reportId").asLong()).isEqualTo(unpublished.getId());
        assertThat(first.get("reportStatus").asText()).isEqualTo("UNPUBLISHED");
        assertThat(first.get("totalTaskCount").asInt()).isEqualTo(1);
        assertThat(first.get("doneTaskCount").asInt()).isEqualTo(1);
        assertThat(first.get("completionRate").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(first.get("deliverableCount").asInt()).isEqualTo(2);
        assertThat(second.get("reportId").asLong()).isEqualTo(published.getId());
        assertThat(second.get("reportStatus").asText()).isEqualTo("PUBLISHED");
        assertThat(third.get("reportId").isNull()).isTrue();
        assertThat(third.get("reportStatus").isNull()).isTrue();
        for (JsonNode row : all.get("teams")) {
            long teamId = row.get("teamId").asLong();
            JsonNode selected = httpDashboard(fixture.manager(), fixture.spaceId(), teamId);
            assertThat(selected.get("teams")).hasSize(1);
            assertThat(selected.get("totalTeamCount").asInt()).isEqualTo(3);
            assertThat(selected.get("teams").get(0).get("reportId")).isEqualTo(row.get("reportId"));
            assertThat(selected.get("teams").get(0).get("reportStatus")).isEqualTo(row.get("reportStatus"));
            assertThat(selected.get("teams").get(0).get("members").isArray()).isTrue();
            assertThat(row.get("reportId")).isNotEqualTo(jsonMapper.valueToTree(otherReport.getId()));
        }
        mockMvc.perform(get("/api/spaces/{id}/manager-dashboard", fixture.spaceId()).param("teamId", otherSpace.teamId().toString())
                        .with(authenticated(fixture.manager()))).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/spaces/{id}/manager-dashboard", fixture.spaceId()).with(authenticated(fixture.member())))
                .andExpect(status().isForbidden());
        assertThat(all.toString()).doesNotContain("snapshot", "totalScore", "midEvaluationAverage", "evaluatorId", "reason");
        assertThat(jdbcTemplate.queryForList("SELECT * FROM contribution_reports ORDER BY id")).isEqualTo(before);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class)).isEqualTo(activityCount);
    }

    @Test @DisplayName("관리자 대시보드 경로·선택 ID는 양수이며 세션·권한·대상 존재 오류를 구분한다")
    void validatesHttpInputAndAccess() throws Exception {
        Fixture fixture = fixture();
        mockMvc.perform(get("/api/spaces/{id}/manager-dashboard", fixture.spaceId()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        for (String spaceId : List.of("0", "-1", "invalid")) {
            mockMvc.perform(get("/api/spaces/{id}/manager-dashboard", spaceId).with(authenticated(fixture.manager())))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        for (String teamId : List.of("0", "-1", "invalid")) {
            mockMvc.perform(get("/api/spaces/{id}/manager-dashboard", fixture.spaceId()).param("teamId", teamId)
                            .with(authenticated(fixture.manager())))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(get("/api/spaces/{id}/manager-dashboard", fixture.spaceId()).with(authenticated(fixture.leader())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/spaces/{id}/manager-dashboard", Long.MAX_VALUE).with(authenticated(fixture.manager())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
        mockMvc.perform(get("/api/spaces/{id}/manager-dashboard", fixture.spaceId()).param("teamId", Long.toString(Long.MAX_VALUE))
                        .with(authenticated(fixture.manager())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
    }

    @Test @DisplayName("대시보드 조회 권한은 관리자에게 팀 작업 수정·작업 완료·가입 승인 권한을 부여하지 않는다")
    void preservesTeamWritePermissionBoundary() throws Exception {
        Fixture fixture = fixture();
        long taskId = createTask(fixture, 1, "IN_PROGRESS", Map.of(fixture.member(), 100));
        UUID applicant = addSpaceUser(fixture.spaceId(), "신청자");
        TeamMembership application = teamMembershipRepository.save(new TeamMembership(fixture.teamId(), fixture.spaceId(), applicant,
                TeamMembershipStatus.PENDING, AS_OF));
        httpDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        mockMvc.perform(patch("/api/tasks/{id}", taskId).with(authenticated(fixture.manager())).with(csrf())
                        .contentType("application/json").content("{\"expectedVersion\":0,\"title\":\"관리자 수정\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/tasks/{id}", taskId).with(authenticated(fixture.manager())).with(csrf())
                        .contentType("application/json").content("{\"expectedVersion\":0,\"status\":\"DONE\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/team-applications/{id}", application.getId()).with(authenticated(fixture.manager())).with(csrf())
                        .contentType("application/json").content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isForbidden());
    }

    @Test @DisplayName("DRAFT MID·FINAL은 예정 회차로 순서대로 반환하고 팀별 필수·제출·미제출 수를0으로 표시한다")
    void returnsDraftRoundsWithZeroCounts() throws Exception {
        Fixture fixture = fixture();
        jdbcTemplate.update("UPDATE spaces SET team_building_closes_at=? WHERE id=?", AS_OF.minusSeconds(1), fixture.spaceId());
        long mid = evaluationRoundService.create(fixture.manager(), fixture.spaceId(), new CreateEvaluationRoundRequest(
                EvaluationRoundType.MID, AS_OF, AS_OF.plusHours(1))).id();
        long finalRound = evaluationRoundService.create(fixture.manager(), fixture.spaceId(), new CreateEvaluationRoundRequest(
                EvaluationRoundType.FINAL, AS_OF.plusHours(1), AS_OF.plusHours(2))).id();

        JsonNode result = httpDashboard(fixture.manager(), fixture.spaceId(), null).get("missingPeerSubmissions");

        assertThat(result).hasSize(2);
        assertThat(result.get(0).get("roundId").asLong()).isEqualTo(mid);
        assertThat(result.get(1).get("roundId").asLong()).isEqualTo(finalRound);
        for (JsonNode round : result) {
            assertFields(round, "roundId", "type", "status", "requiredCount", "submittedCount", "missingCount", "teams");
            assertThat(round.get("status").asText()).isEqualTo("DRAFT");
            assertSubmissionCounts(round, 0, 0, 0);
            assertThat(round.get("teams")).hasSize(1);
            assertSubmissionCounts(round.get("teams").get(0), 0, 0, 0);
            assertFields(round.get("teams").get(0), "teamId", "requiredCount", "submittedCount", "missingCount");
        }
    }

    @Test @DisplayName("회차 없는 경우와 팀 없는 DRAFT를 구분하며 DRAFT 조회로 상태를 변경하지 않는다")
    void preservesDraftWithNoTeams() throws Exception {
        UUID manager = createUser("관리자");
        long spaceId = spaceService.createSpace(manager, "팀 없는 공간", null, AS_OF, AS_OF.plusDays(3)).getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, AS_OF.minusDays(1), AS_OF.plusHours(1), 0L);
        jdbcTemplate.update("UPDATE spaces SET team_building_closes_at=? WHERE id=?", AS_OF.minusHours(1), spaceId);
        assertThat(httpDashboard(manager, spaceId, null).get("missingPeerSubmissions").isEmpty()).isTrue();
        evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(EvaluationRoundType.MID, AS_OF, AS_OF.plusHours(1)));

        JsonNode result = httpDashboard(manager, spaceId, null).get("missingPeerSubmissions");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).get("status").asText()).isEqualTo("DRAFT");
        assertThat(result.get(0).get("teams").isEmpty()).isTrue();
        assertSubmissionCounts(result.get(0), 0, 0, 0);
    }

    @Test @DisplayName("실제 최종 제출 인원만 세며 임시 응답·대상별 응답·다른 팀은 제출 집계에 섞지 않는다")
    void countsActualFinalSubmissionsWithinSelectedTeams() throws Exception {
        Fixture fixture = fixture();
        UUID secondLeader = addSpaceUser(fixture.spaceId(), "다른 팀 리더");
        UUID secondMember = addSpaceUser(fixture.spaceId(), "다른 팀원");
        long secondTeam = teamService.createTeam(secondLeader, fixture.spaceId(), "다른 팀").id();
        addMembership(fixture, secondMember, TeamMembershipStatus.APPROVED, secondTeam);
        jdbcTemplate.update("UPDATE spaces SET team_building_closes_at=? WHERE id=?", AS_OF.minusSeconds(1), fixture.spaceId());
        long roundId = evaluationRoundService.create(fixture.manager(), fixture.spaceId(), new CreateEvaluationRoundRequest(
                EvaluationRoundType.MID, AS_OF, AS_OF.plusHours(1))).id();
        processSchedulesAndGetRound(fixture.manager(), roundId);
        for (UUID target : List.of(fixture.member(), fixture.colleague())) {
            savePeerResponse(fixture.leader(), roundId, target, new SavePeerResponseRequest(new PeerScores(4, 4, 4, 4), null));
        }
        JsonNode saved = httpDashboard(fixture.manager(), fixture.spaceId(), null).get("missingPeerSubmissions").get(0);
        assertSubmissionCounts(saved, 5, 0, 5);
        submitPeerResponse(fixture.leader(), roundId);
        savePeerResponse(secondLeader, roundId, secondMember, new SavePeerResponseRequest(new PeerScores(4, 4, 4, 4), null));
        submitPeerResponse(secondLeader, roundId);

        JsonNode all = httpDashboard(fixture.manager(), fixture.spaceId(), null).get("missingPeerSubmissions").get(0);
        JsonNode selected = httpDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId()).get("missingPeerSubmissions").get(0);

        assertSubmissionCounts(all, 5, 2, 3);
        assertSubmissionCounts(selected, 3, 1, 2);
        assertThat(all.get("teams")).hasSize(2);
        assertThat(all.get("teams").get(0).get("teamId").asLong()).isEqualTo(fixture.teamId());
        assertThat(all.get("teams").get(1).get("teamId").asLong()).isEqualTo(secondTeam);
        assertThat(selected.get("teams")).hasSize(1);
        assertSubmissionCounts(selected.get("teams").get(0), 3, 1, 2);
        assertFields(all, "roundId", "type", "status", "requiredCount", "submittedCount", "missingCount", "teams");
        assertFields(all.get("teams").get(0), "teamId", "requiredCount", "submittedCount", "missingCount");
    }

    @Test @DisplayName("마감 회차의 미제출 인원은 유지되고 대시보드 조회로 회차·참여자·원문을 변경하지 않는다")
    void readsClosedRoundWithoutMutatingEvaluationData() throws Exception {
        Fixture fixture = fixture();
        jdbcTemplate.update("UPDATE spaces SET team_building_closes_at=? WHERE id=?", AS_OF.minusSeconds(1), fixture.spaceId());
        long roundId = evaluationRoundService.create(fixture.manager(), fixture.spaceId(), new CreateEvaluationRoundRequest(
                EvaluationRoundType.MID, AS_OF, AS_OF.plusHours(1))).id();
        processSchedulesAndGetRound(fixture.manager(), roundId);
        for (UUID target : List.of(fixture.member(), fixture.colleague())) {
            savePeerResponse(fixture.leader(), roundId, target, new SavePeerResponseRequest(new PeerScores(4, 4, 4, 4), null));
        }
        submitPeerResponse(fixture.leader(), roundId);
        // 마감된 조회 상태를 준비한다. 마감 전이는 회차 API의 계약 테스트가 담당한다.
        jdbcTemplate.update("UPDATE evaluation_rounds SET status='CLOSED' WHERE id=?", roundId);
        List<Map<String, Object>> roundBefore = jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds WHERE id=?", roundId);
        List<Map<String, Object>> participantsBefore = jdbcTemplate.queryForList("SELECT * FROM evaluation_round_participants WHERE round_id=? ORDER BY id", roundId);
        List<Map<String, Object>> responsesBefore = jdbcTemplate.queryForList("SELECT * FROM peer_evaluations WHERE round_id=? ORDER BY id", roundId);

        JsonNode result = httpDashboard(fixture.manager(), fixture.spaceId(), null).get("missingPeerSubmissions").get(0);

        assertThat(result.get("status").asText()).isEqualTo("CLOSED");
        assertSubmissionCounts(result, 3, 1, 2);
        assertFields(result, "roundId", "type", "status", "requiredCount", "submittedCount", "missingCount", "teams");
        assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_rounds WHERE id=?", roundId)).isEqualTo(roundBefore);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM evaluation_round_participants WHERE round_id=? ORDER BY id", roundId)).isEqualTo(participantsBefore);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM peer_evaluations WHERE round_id=? ORDER BY id", roundId)).isEqualTo(responsesBefore);
    }

    @Test @DisplayName("전체 조회는 팀을 오름차순으로 반환하고 공동 담당·산출물 수로 작업 집계를 중복하지 않는다")
    void summarizesTeamsWithoutDuplicatingTasks() {
        Fixture fixture = fixture();
        long done = createTask(fixture, 3, "DONE", Map.of(fixture.member(), 33, fixture.colleague(), 67));
        createTask(fixture, 1, "TODO", Map.of(fixture.member(), 100));
        createTask(fixture, 2, "IN_PROGRESS", Map.of(fixture.colleague(), 100));
        createTask(fixture, 5, "REVISING", Map.of(fixture.member(), 100));
        addStoredDeliverable(fixture, done);
        addStoredDeliverable(fixture, done);
        deliverableCommandService.createTextDeliverable(fixture.leader(), fixture.teamId(),
                new CreateDeliverableRequest(null, "팀 공용 자료", null, "팀의 공용 자료입니다."));
        UUID secondLeader = addSpaceUser(fixture.spaceId(), "다른 리더");
        long secondTeamId = teamService.createTeam(secondLeader, fixture.spaceId(), "빈 팀").id();
        Fixture otherSpace = fixture();
        createTask(otherSpace, 8, "DONE", Map.of(otherSpace.member(), 100));

        ManagerDashboardResponse result = managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), null);

        assertThat(result.spaceName()).isEqualTo("관리자 현황 공간");
        assertThat(result.asOf()).isEqualTo(AS_OF);
        assertThat(result.teamId()).isNull();
        assertThat(result.totalTeamCount()).isEqualTo(2);
        assertThat(result.teams()).extracting(ManagerTeamOverview::teamId).containsExactly(fixture.teamId(), secondTeamId);
        ManagerTeamOverview first = result.teams().get(0);
        assertThat(first.leaderId()).isEqualTo(fixture.leader());
        assertThat(first.leaderName()).isEqualTo("리더");
        assertThat(first.approvedMemberCount()).isEqualTo(3);
        assertThat(first.hasMinimumMembers()).isTrue();
        assertThat(first.totalTaskCount()).isEqualTo(4);
        assertThat(List.of(first.todoTaskCount(), first.inProgressTaskCount(), first.revisingTaskCount(), first.doneTaskCount()))
                .containsExactly(1, 1, 1, 1);
        assertThat(first.completionRate()).isEqualByComparingTo("27.27");
        assertThat(first.deliverableCount()).isEqualTo(3);
        assertThat(first.members()).isNull();
        ManagerTeamOverview second = result.teams().get(1);
        assertThat(second.approvedMemberCount()).isEqualTo(1);
        assertThat(second.hasMinimumMembers()).isFalse();
        assertThat(second.totalTaskCount()).isZero();
        assertThat(second.completionRate()).isNull();
        assertThat(second.deliverableCount()).isZero();
    }

    @Test @DisplayName("팀 선택은 승인 전원을 포함하며 배분 완료 가중치·공동 설명 누락·개인 수행 지연을 구분한다")
    void summarizesCurrentApprovedMembers() {
        Fixture fixture = fixture();
        createTask(fixture, 3, "DONE", Map.of(fixture.member(), 33, fixture.colleague(), 67));
        long shared = createTask(fixture, 2, "IN_PROGRESS", Map.of(fixture.member(), 50, fixture.colleague(), 50));
        jdbcTemplate.update("UPDATE tasks SET due_at=? WHERE id=?", AS_OF.minusSeconds(1), shared);
        jdbcTemplate.update("UPDATE task_assignments SET contribution_description=?, contribution_updated_at=? WHERE task_id=? AND user_id=?",
                "공동 작업의 수행 내용을 작성합니다.", AS_OF, shared, fixture.colleague());
        long pending = createTask(fixture, 5, "REVISING", Map.of(fixture.member(), 100));
        jdbcTemplate.update("UPDATE tasks SET due_at=? WHERE id=?", AS_OF.minusSeconds(1), pending);
        createTask(fixture, 1, "TODO", Map.of(fixture.member(), 100));
        UUID applicant = addSpaceUser(fixture.spaceId(), "신청자");
        addMembership(fixture, applicant, TeamMembershipStatus.PENDING);
        UUID rejected = addSpaceUser(fixture.spaceId(), "거절된 사용자");
        addMembership(fixture, rejected, TeamMembershipStatus.REJECTED);

        ManagerDashboardResponse result = managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        assertThat(result.teamId()).isEqualTo(fixture.teamId());
        assertThat(result.teams()).hasSize(1);
        ManagerTeamOverview team = result.teams().get(0);
        assertThat(team.overdueTaskCount()).isEqualTo(2);
        assertThat(team.pendingApplications()).isEqualTo(1);
        assertThat(team.members()).extracting(ManagerMemberOverview::userId)
                .containsExactlyElementsOf(List.of(fixture.leader(), fixture.member(), fixture.colleague()).stream()
                        .sorted(Comparator.comparing(UUID::toString)).toList());
        ManagerMemberOverview member = member(team, fixture.member());
        assertThat(member.assignedTaskCount()).isEqualTo(4);
        assertThat(List.of(member.todoTaskCount(), member.inProgressTaskCount(), member.revisingTaskCount(), member.doneTaskCount()))
                .containsExactly(1, 1, 1, 1);
        assertThat(member.overdueTaskCount()).isEqualTo(2);
        assertThat(member.completedWorkWeight()).isEqualByComparingTo("0.99");
        assertThat(member.missingContributionDescriptionCount()).isEqualTo(3);
        assertThat(member(team, fixture.colleague()).completedWorkWeight()).isEqualByComparingTo("2.01");
        assertThat(member(team, fixture.colleague()).missingContributionDescriptionCount()).isZero();
        ManagerMemberOverview leader = member(team, fixture.leader());
        assertThat(leader.assignedTaskCount()).isZero();
        assertThat(leader.completedWorkWeight()).isEqualByComparingTo("0.00");
        assertThat(leader.missingContributionDescriptionCount()).isZero();
    }

    @Test @DisplayName("팀 필터는 전체 팀·미소속 수를 유지하고 기간 종료 뒤 대기 신청도 포함한다")
    void preservesSpaceTotalsAndCountsPendingApplications() {
        Fixture fixture = fixture();
        UUID secondLeader = addSpaceUser(fixture.spaceId(), "두 번째 리더");
        long secondTeam = teamService.createTeam(secondLeader, fixture.spaceId(), "다른 팀").id();
        UUID applicant = addSpaceUser(fixture.spaceId(), "대기 사용자");
        addMembership(fixture, applicant, TeamMembershipStatus.PENDING);
        UUID secondApplicant = addSpaceUser(fixture.spaceId(), "두 번째 대기 사용자");
        teamMembershipRepository.save(new TeamMembership(secondTeam, fixture.spaceId(), secondApplicant, TeamMembershipStatus.PENDING, AS_OF));
        UUID thirdApplicant = addSpaceUser(fixture.spaceId(), "세 번째 대기 사용자");
        addMembership(fixture, thirdApplicant, TeamMembershipStatus.PENDING, secondTeam);
        UUID rejected = addSpaceUser(fixture.spaceId(), "거절 사용자");
        addMembership(fixture, rejected, TeamMembershipStatus.REJECTED);
        addSpaceUser(fixture.spaceId(), "신청하지 않은 사용자");
        Fixture otherSpace = fixture();
        spaceMembershipRepository.save(new SpaceMembership(otherSpace.spaceId(), rejected, SpaceMemberRole.USER));
        addMembership(otherSpace, rejected, TeamMembershipStatus.APPROVED);
        jdbcTemplate.update("UPDATE spaces SET team_building_closes_at=? WHERE id=?", AS_OF.minusSeconds(1), fixture.spaceId());

        ManagerDashboardResponse all = managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), null);
        ManagerDashboardResponse selected = managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        assertThat(all.totalTeamCount()).isEqualTo(2);
        assertThat(all.unassignedCount()).isEqualTo(5);
        assertThat(all.pendingApplications()).isEqualTo(3);
        assertThat(selected.totalTeamCount()).isEqualTo(all.totalTeamCount());
        assertThat(selected.unassignedCount()).isEqualTo(all.unassignedCount());
        assertThat(selected.pendingApplications()).isEqualTo(1);
        assertThat(selected.teams()).extracting(ManagerTeamOverview::teamId).containsExactly(fixture.teamId());
    }

    @Test @DisplayName("지연은 마감 초과만 세고 정체는 IN_PROGRESS·REVISING의 48시간 경계를 포함한다")
    void appliesOverdueAndStaleTimeBoundaries() {
        Fixture fixture = fixture();
        for (String taskStatus : List.of("TODO", "IN_PROGRESS", "REVISING", "DONE")) {
            for (int offset : List.of(-1, 0, 1)) {
                long task = createTask(fixture, 1, taskStatus, Map.of(fixture.member(), 100));
                jdbcTemplate.update("UPDATE tasks SET due_at=?, last_activity_at=? WHERE id=?", AS_OF.plusNanos(offset * 1000L),
                        AS_OF.minusHours(48).plusNanos(offset * 1000L), task);
            }
        }

        ManagerDashboardResponse result = managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        assertThat(result.overdueTaskCount()).isEqualTo(3);
        assertThat(result.staleTaskCount()).isEqualTo(4);
        assertThat(result.teams().get(0).totalTaskCount()).isEqualTo(12);
        assertThat(member(result.teams().get(0), fixture.member()).overdueTaskCount()).isEqualTo(3);
        assertThat(result.teams().get(0).completionRate()).isEqualByComparingTo("25.00");
    }

    @Test @DisplayName("팀 없는 스페이스는 빈 배열과 건수0을 반환하며 일반 사용자의 팀 소속만 제외한다")
    void handlesEmptySpace() {
        UUID manager = createUser("관리자");
        long space = spaceService.createSpace(manager, "빈 공간", null, AS_OF, AS_OF.plusDays(10)).getId();
        addSpaceUser(space, "미소속 사용자");

        ManagerDashboardResponse result = managerDashboardService.getDashboard(manager, space, null);

        assertThat(result.totalTeamCount()).isZero();
        assertThat(result.unassignedCount()).isEqualTo(1);
        assertThat(result.pendingApplications()).isZero();
        assertThat(result.overdueTaskCount()).isZero();
        assertThat(result.staleTaskCount()).isZero();
        assertThat(result.teams()).isEmpty();
    }

    @Test @DisplayName("진행률은 중간 합계를 유지하고 최종 소수 셋째 자리5를 올림한다")
    void roundsOnlyFinalProgressRate() {
        Fixture fixture = fixture();
        createTask(fixture, 1, "DONE", Map.of(fixture.member(), 100));
        for (int weight : List.of(8, 8, 8, 5, 2)) createTask(fixture, weight, "TODO", Map.of(fixture.member(), 100));

        assertThat(managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), null).teams().get(0).completionRate())
                .isEqualByComparingTo("3.13");
    }

    @Test @DisplayName("일반 팀원·다른 관리자·다른 스페이스 팀은403이고 존재하지 않는 대상은404다")
    void enforcesSpaceManagerAndSelectedTeamScope() {
        Fixture fixture = fixture();
        Fixture other = fixture();
        assertError(() -> managerDashboardService.getDashboard(fixture.member(), fixture.spaceId(), null), "FORBIDDEN", 403);
        assertError(() -> managerDashboardService.getDashboard(other.manager(), fixture.spaceId(), null), "FORBIDDEN", 403);
        assertError(() -> managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), other.teamId()), "FORBIDDEN", 403);
        assertError(() -> managerDashboardService.getDashboard(fixture.manager(), Long.MAX_VALUE, null), "SPACE_NOT_FOUND", 404);
        assertError(() -> managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), Long.MAX_VALUE), "TEAM_NOT_FOUND", 404);
        assertError(() -> managerDashboardService.getDashboard(fixture.member(), fixture.spaceId(), Long.MAX_VALUE), "FORBIDDEN", 403);
    }

    @Test @DisplayName("삭제 동결·구성 고정 중에도 읽으며 인원 조건과 실제 업무 가능 여부를 구분한다")
    void preservesReadAccessWithoutMutatingActivity() {
        Fixture fixture = fixture();
        createTask(fixture, 1, "TODO", Map.of(fixture.member(), 100));
        teamDeletionService.createDeletionRequest(fixture.leader(), fixture.teamId());
        jdbcTemplate.update("UPDATE spaces SET membership_locked_at=? WHERE id=?", AS_OF, fixture.spaceId());
        List<Map<String, Object>> before = jdbcTemplate.queryForList("SELECT version, updated_at, last_activity_at FROM tasks WHERE team_id=?", fixture.teamId());
        long logCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class);

        ManagerDashboardResponse result = managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());

        assertThat(result.teams().get(0).hasMinimumMembers()).isTrue();
        assertThat(result.teams().get(0).totalTaskCount()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForList("SELECT version, updated_at, last_activity_at FROM tasks WHERE team_id=?", fixture.teamId())).isEqualTo(before);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class)).isEqualTo(logCount);
    }

    @Test @DisplayName("팀·개인 집계 중 상태와 배분이 원자적으로 바뀌어도 동일 시점 결과를 반환한다")
    void preservesSnapshotAcrossTeamAndMemberTotals() throws Exception {
        Fixture fixture = fixture();
        long task = createTask(fixture, 2, "TODO", Map.of(fixture.member(), 50, fixture.colleague(), 50));
        CyclicBarrier start = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writer = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int iteration = 0; iteration < 30; iteration++) {
                    boolean done = iteration % 2 == 0;
                    new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                        jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ? THEN updated_at ELSE NULL END, weight=? WHERE id=?", done ? "DONE" : "TODO", done, done ? 8 : 2, task);
                        jdbcTemplate.update("UPDATE task_assignments SET allocation_percent=? WHERE task_id=? AND user_id=?", done ? 25 : 50, task, fixture.member());
                        jdbcTemplate.update("UPDATE task_assignments SET allocation_percent=? WHERE task_id=? AND user_id=?", done ? 75 : 50, task, fixture.colleague());
                    });
                }
                return null;
            });
            var reader = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int iteration = 0; iteration < 30; iteration++) {
                    ManagerDashboardResponse result = managerDashboardService.getDashboard(fixture.manager(), fixture.spaceId(), fixture.teamId());
                    ManagerTeamOverview team = result.teams().get(0);
                    ManagerMemberOverview member = member(team, fixture.member());
                    if (team.doneTaskCount() == 1) {
                        assertThat(team.completionRate()).isEqualByComparingTo("100");
                        assertThat(member.doneTaskCount()).isEqualTo(1);
                        assertThat(member.completedWorkWeight()).isEqualByComparingTo("2");
                    } else {
                        assertThat(team.todoTaskCount()).isEqualTo(1);
                        assertThat(team.completionRate()).isEqualByComparingTo("0");
                        assertThat(member.todoTaskCount()).isEqualTo(1);
                        assertThat(member.completedWorkWeight()).isEqualByComparingTo("0");
                    }
                }
                return null;
            });
            writer.get(20, TimeUnit.SECONDS);
            reader.get(20, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }

    private ContributionReport storedReport(Long teamId, boolean published) {
        // 리포트 생성·공개 조건은 리포트 API 계약 테스트에서 검증한다.
        ContributionReport report = new ContributionReport(teamId,
                new ReportSnapshot(AS_OF.minusHours(1), 1L, 2L, 2, List.of(), List.of(),
                        ReportWeights.defaults()), AS_OF.minusMinutes(30));
        if (published) report.publish(AS_OF.minusMinutes(10));
        return contributionReportRepository.saveAndFlush(report);
    }

    private Fixture fixture() {
        UUID manager = createUser("관리자");
        long spaceId = spaceService.createSpace(manager, "관리자 현황 공간", null, AS_OF.plusDays(1), AS_OF.plusDays(30)).getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, AS_OF.minusDays(1), AS_OF.plusDays(1), 0L);
        UUID leader = addSpaceUser(spaceId, "리더");
        UUID member = addSpaceUser(spaceId, "팀원");
        UUID colleague = addSpaceUser(spaceId, "팀원");
        long teamId = teamService.createTeam(leader, spaceId, "관리자 현황 팀").id();
        Fixture fixture = new Fixture(manager, leader, member, colleague, spaceId, teamId);
        addMembership(fixture, member, TeamMembershipStatus.APPROVED);
        addMembership(fixture, colleague, TeamMembershipStatus.APPROVED);

        return fixture;
    }

    private UUID createUser(String name) {
        String subject = "dashboard-" + UUID.randomUUID();
        return authService.login(new GoogleIdentity(subject, subject + "@example.invalid", name)).id();
    }

    private UUID addSpaceUser(long spaceId, String name) {
        UUID userId = createUser(name);
        spaceMembershipRepository.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER));
        return userId;
    }

    private void addMembership(Fixture fixture, UUID user, TeamMembershipStatus status) {
        addMembership(fixture, user, status, fixture.teamId());
    }

    private void addMembership(Fixture fixture, UUID user, TeamMembershipStatus status, long teamId) {
        teamMembershipRepository.save(new TeamMembership(teamId, fixture.spaceId(), user, status, AS_OF));
    }

    private long createTask(Fixture fixture, int weight, String status, Map<UUID, Integer> allocation) {
        List<TaskAssigneeRequest> assignees = allocation.entrySet().stream()
                .map(entry -> new TaskAssigneeRequest(entry.getKey(), entry.getValue())).toList();
        long task = taskCommandService.createTask(fixture.member(), fixture.teamId(), new CreateTaskRequest("작업 집계", "수행 결과를 작성합니다.",
                weight * 30, AS_OF.minusDays(1), AS_OF.plusDays(3), assignees)).id();
        jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ?='DONE' THEN updated_at ELSE NULL END WHERE id=?", status, status, task);
        return task;
    }

    private void addStoredDeliverable(Fixture fixture, long taskId) {
        // 잠긴 작업에 연결된 현재 자료를 준비한다. 등록 권한/전이는 산출물 API 계약 테스트가 담당한다.
        jdbcTemplate.update("INSERT INTO deliverables(team_id,task_id,author_id,title,type,text,version,created_at,updated_at) VALUES(?,?,?,?,'TEXT',?,0,?,?)",
                fixture.teamId(), taskId, fixture.member(), "결과 자료", "작업 결과를 기록한 자료입니다.", AS_OF, AS_OF);
    }

    private ManagerMemberOverview member(ManagerTeamOverview team, UUID userId) {
        return team.members().stream().filter(member -> member.userId().equals(userId)).findFirst().orElseThrow();
    }

    private void assertError(Runnable operation, String code, int status) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ApiException.class, error -> {
            assertThat(error.getCode()).isEqualTo(code);
            assertThat(error.getStatus().value()).isEqualTo(status);
        });
    }

    private JsonNode httpDashboard(UUID userId, Long spaceId, Long teamId) throws Exception {
        var request = get("/api/spaces/{id}/manager-dashboard", spaceId).with(authenticated(userId));
        if (teamId != null) request.param("teamId", teamId.toString());
        return jsonMapper.readTree(mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private long storedRound(Fixture fixture, EvaluationRoundType type, String roundStatus,
                             LocalDateTime opensAt, LocalDateTime closesAt) {
        return jdbcTemplate.queryForObject("INSERT INTO evaluation_rounds(space_id,type,status,opens_at,closes_at,version) VALUES(?,?,?,?,?,0) RETURNING id",
                Long.class, fixture.spaceId(), type.name(), roundStatus, opensAt, closesAt);
    }

    private void savePeerResponse(UUID userId, long roundId, UUID targetId, SavePeerResponseRequest request) throws Exception {
        mockMvc.perform(put("/api/evaluation-rounds/{roundId}/responses/{targetId}", roundId, targetId)
                        .with(authenticated(userId)).with(csrf()).contentType("application/json")
                        .content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isOk());
    }

    private void submitPeerResponse(UUID userId, long roundId) throws Exception {
        mockMvc.perform(post("/api/evaluation-rounds/{roundId}/submit", roundId)
                        .with(authenticated(userId)).with(csrf()))
                .andExpect(status().isOk());
    }

    private RequestPostProcessor authenticated(UUID userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private void assertFields(JsonNode value, String... fields) {
        assertThat(value.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(fields);
    }

    private void assertSubmissionCounts(JsonNode value, int required, int submitted, int missing) {
        assertThat(value.get("requiredCount").asInt()).isEqualTo(required);
        assertThat(value.get("submittedCount").asInt()).isEqualTo(submitted);
        assertThat(value.get("missingCount").asInt()).isEqualTo(missing);
    }
}
