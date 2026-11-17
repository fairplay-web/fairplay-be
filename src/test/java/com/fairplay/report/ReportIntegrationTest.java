package com.fairplay.report;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.notification.NotificationFilter;
import com.fairplay.notification.NotificationType;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamLeaveService;
import org.springframework.beans.factory.annotation.Autowired;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReportIntegrationTest extends ReportIntegrationSupport {
    @Autowired TeamLeaveService teamLeaveService;

    @Test @DisplayName("탈퇴자의 완료 작업 배분을 팀 합계에 유지하되 평가 대상에게 이전하지 않는다")
    void preservesDepartedContributionInReportDenominator() throws Exception {
        Fixture original = fixture("departed", 3);
        UUID leader = original.leader();
        UUID other = original.members().get(1);
        UUID departing = original.members().get(2);
        ReadyTask task = completeTask(original, 5, Map.of(leader, 30, departing, 70));

        teamLeaveService.leaveTeam(departing, original.teamId(), null);

        var detail = taskQueryService.getTask(leader, task.taskId());
        assertThat(detail.task().assignees()).anySatisfy(assignment -> {
            assertThat(assignment.userId()).isEqualTo(departing);
            assertThat(assignment.allocationPercent()).isEqualTo(70);
        });
        assertThat(detail.contributions()).anySatisfy(contribution -> {
            assertThat(contribution.userId()).isEqualTo(departing);
            assertThat(contribution.contributionDescription()).isEqualTo(PRIVATE_CONTRIBUTION);
        });
        Fixture active = new Fixture(original.prefix(), original.manager(), original.spaceId(),
                original.teamId(), List.of(leader, other));
        finishRounds(active, uniformScores(active, 3), uniformScores(active, 3));
        JsonNode report = generate(active);
        assertThat(report.get("evaluatedMemberCount").asInt()).isEqualTo(2);
        assertThat(report.get("members")).extracting(row -> row.get("userId").asText())
                .containsExactlyInAnyOrder(leader.toString(), other.toString());
        assertDecimal(member(report, leader).get("details").get("taskRatioPercent"), "30.0000");
        assertDecimal(member(report, leader).get("totalScore"), "60.0");
        publish(active);
        mockMvc.perform(get(path(active.teamId())).with(as(departing))).andExpect(status().isForbidden());
        mockMvc.perform(get(path(active.teamId()) + "/evidence").with(as(leader)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workSummary.teamUnits").value(5));
    }

    @Test @DisplayName("리더가 탈퇴한 담당자의 완료 작업을 재배정하며 수정 중으로 전환한다")
    void reassignsCompletedWorkWhenReopening() {
        Fixture original = fixture("departed-reopen", 3);
        UUID leader = original.leader();
        UUID departing = original.members().get(2);
        ReadyTask task = completeTask(original, 5, Map.of(departing, 100));
        teamLeaveService.leaveTeam(departing, original.teamId(), null);

        var detail = taskQueryService.getTask(leader, task.taskId());
        taskCommandService.updateTask(leader, task.taskId(), new UpdateTaskRequest(detail.task().version(), null, null,
                null, null, null, TaskStatus.REVISING, List.of(new TaskAssigneeRequest(leader, 100)), null));

        var reopened = taskQueryService.getTask(leader, task.taskId());
        assertThat(reopened.task().status()).isEqualTo(TaskStatus.REVISING);
        assertThat(reopened.task().assignees()).singleElement()
                .satisfies(assignment -> assertThat(assignment.userId()).isEqualTo(leader));
        assertThat(reopened.deliverableSummary()).isEqualTo(detail.deliverableSummary());
    }

    @Test @DisplayName("팀 리포트를 한 번 생성해 관리자 산정 요약과 공개 후 팀원의 본인 내역을 제공한다")
    void generatesPublishesAndLimitsDetailsByViewer() throws Exception {
        Fixture fixture = fixture("main", 3);
        UUID first = fixture.members().get(0), second = fixture.members().get(1), third = fixture.members().get(2);
        completeTask(fixture, 5, Map.of(first, 60, second, 40));
        EvaluationRounds evaluation = finishRounds(fixture,
                Map.of(first, new PeerScores(5, 4, 3, 4), second, new PeerScores(3, 2, 4, 3), third, score(3)),
                Map.of(first, score(5), second, score(4), third, score(1)));
        mockMvc.perform(get(path(fixture.teamId())).with(as(fixture.manager()))).andExpect(status().isOk()).andExpect(content().string("null"));

        JsonNode generated = generate(fixture);

        assertThat(generated.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                "id", "teamId", "status", "cutoffAt", "createdAt", "publishedAt", "members", "weights", "evaluatedMemberCount", "workloadSummary");
        assertThat(generated.get("weights")).isEqualTo(jsonMapper.readTree("{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":20}"));
        assertThat(generated.get("status").asText()).isEqualTo("UNPUBLISHED");
        assertThat(generated.get("publishedAt").isNull()).isTrue();
        assertThat(generated.get("evaluatedMemberCount").asInt()).isEqualTo(3);
        assertThat(LocalDateTime.parse(generated.get("cutoffAt").asText()).toInstant(ZoneOffset.ofHours(9))).isEqualTo(evaluation.finalRound().opensAt().toInstant(ZoneOffset.ofHours(9)));
        assertDecimal(member(generated, first).get("totalScore"), "98.0");
        assertDecimal(member(generated, second).get("totalScore"), "92.0");
        assertDecimal(member(generated, third).get("totalScore"), "10.0");
        JsonNode details = member(generated, first).get("details");
        assertDecimal(details.get("taskRatioPercent"), "60.0000");
        assertDecimal(details.get("midEvaluationAverage"), "4.0000");
        assertDecimal(details.get("midEvaluationScore"), "80.0000");
        assertDecimal(details.get("finalEvaluationAverage"), "5.0000");
        assertDecimal(details.get("finalEvaluationScore"), "100.0000");
        assertDecimal(details.get("taskScore"), "100.0000");
        assertDecimal(details.get("taskWeightedScore"), "70.0000");
        assertDecimal(details.get("midWeightedScore"), "8.0000");
        assertDecimal(details.get("finalWeightedScore"), "20.0000");
        assertDecimal(member(generated, third).get("details").get("taskRatioPercent"), "0.0000");
        for (UUID userId : fixture.members()) mockMvc.perform(get(path(fixture.teamId())).with(as(userId)))
                .andExpect(status().isOk()).andExpect(content().string("null"));

        String snapshot = jdbcTemplate.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId());
        assertThat(snapshot).doesNotContain(PRIVATE_REASON, PRIVATE_CONTRIBUTION, "evaluatorId", "reason", "text");
        authService.login(new GoogleIdentity(fixture.prefix() + "-member0", "changed@example.com", "변경된 표시 이름"));
        mutableClock.set(mutableClock.now().plusMinutes(1));
        JsonNode reused = generate(fixture);
        assertThat(reused).isEqualTo(generated);

        JsonNode published = publish(fixture);
        notificationWorker.deliverPending();
        for (UUID userId : fixture.members()) {
            assertThat(notificationService.list(userId, NotificationFilter.ALL, false, 100, null).items())
                    .filteredOn(item -> item.type() == NotificationType.CONTRIBUTION_REPORT_PUBLISHED)
                    .singleElement().satisfies(item -> {
                        assertThat(item.target().id()).isEqualTo(generated.get("id").asLong());
                        assertThat(item.accessible()).isTrue();
                    });
        }
        assertThat(published.get("status").asText()).isEqualTo("PUBLISHED");
        assertThat(member(published, first).get("name").asText()).isEqualTo(fixture.prefix() + "-member0");
        assertThat(published.get("publishedAt").isTextual()).isTrue();
        for (UUID userId : fixture.members()) {
            JsonNode viewed = json(mockMvc.perform(get(path(fixture.teamId())).with(as(userId))).andExpect(status().isOk()).andReturn());
            assertThat(viewed.get("members")).hasSize(1);
            assertThat(viewed.get("members").get(0)).isEqualTo(member(published, userId));
            assertThat(viewed.get("members").get(0).properties()).extracting(Map.Entry::getKey)
                    .containsExactlyInAnyOrder("userId", "name", "totalScore", "details");
            assertThat(viewed.toString()).doesNotContain(PRIVATE_REASON, PRIVATE_CONTRIBUTION, "evaluatorId", "scores");
        }
        mutableClock.set(mutableClock.now().plusDays(1));
        assertThat(publish(fixture)).isEqualTo(published);
        notificationWorker.deliverPending();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM personal_notifications WHERE type='CONTRIBUTION_REPORT_PUBLISHED'",
                Integer.class)).isEqualTo(fixture.members().size());
        assertThat(generate(fixture)).isEqualTo(published);
        assertThat(jdbcTemplate.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId())).isEqualTo(snapshot);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE target_type='CONTRIBUTION_REPORT'", Integer.class)).isEqualTo(2);
    }

    @Test @DisplayName("리포트 생성과 공개 결과가 대시보드의 동일 팀 ID·상태에 반영된다")
    void connectsReportLifecycleToManagerDashboard() throws Exception {
        // given
        Fixture fixture = fixture("dashboard", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        String endpoint = "/api/spaces/" + fixture.spaceId() + "/manager-dashboard";
        JsonNode before = json(mockMvc.perform(get(endpoint).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
        assertThat(before.get("teams").get(0).get("reportId").isNull()).isTrue();
        assertThat(before.get("teams").get(0).get("reportStatus").isNull()).isTrue();

        // when / then
        JsonNode generated = generate(fixture);
        JsonNode unpublished = json(mockMvc.perform(get(endpoint).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
        assertThat(unpublished.get("teams").get(0).get("reportId")).isEqualTo(generated.get("id"));
        assertThat(unpublished.get("teams").get(0).get("reportStatus")).isEqualTo(generated.get("status"));
        JsonNode published = publish(fixture);
        for (String suffix : List.of("", "?teamId=" + fixture.teamId())) {
            JsonNode result = json(mockMvc.perform(get(endpoint + suffix).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
            assertThat(result.get("teams").get(0).get("reportId")).isEqualTo(published.get("id"));
            assertThat(result.get("teams").get(0).get("reportStatus")).isEqualTo(published.get("status"));
        }
    }

    @Test @DisplayName("리포트 생성·조회·공개는 추가 본문·쿼리를 무시하고 경로·세션·서버 계산 결과를 사용한다")
    void ignoresExtraInputWithoutChangingReportTargetOrScope() throws Exception {
        Fixture fixture = fixture("extra-input", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        String query = "?teamId=99999999&reportId=99999999&userId=" + fixture.leader() + "&expectedVersion=invalid";
        String body = "{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":20,\"teamId\":99999999,\"reportId\":99999999,\"status\":\"PUBLISHED\",\"members\":[]}";

        mockMvc.perform(post(bulkPath(fixture) + query).with(as(fixture.manager()))
                        .with(csrf().asHeader()).contentType("application/json").content(body))
                .andExpect(status().isOk());
        JsonNode generated = getTeamReport(fixture);

        assertThat(generated.get("teamId").asLong()).isEqualTo(fixture.teamId());
        assertThat(generated.get("status").asText()).isEqualTo("UNPUBLISHED");
        assertThat(generated.get("members")).hasSize(2);
        assertThat(generated.get("evaluatedMemberCount").asInt()).isEqualTo(2);
        mockMvc.perform(get(path(fixture.teamId()) + query).with(as(fixture.leader())).content(body))
                .andExpect(status().isOk()).andExpect(content().string("null"));
        assertThat(json(mockMvc.perform(get(path(fixture.teamId()) + query).with(as(fixture.manager())).content(body))
                .andExpect(status().isOk()).andReturn())).isEqualTo(generated);
        mockMvc.perform(post(publishPath(fixture) + query).with(as(fixture.leader()))
                        .with(csrf().asHeader()).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(post(publishPath(fixture) + query)
                        .with(as(fixture.manager())).with(csrf().asHeader()).contentType("application/json").content("ignored payload"))
                .andExpect(status().isOk());
        JsonNode published = getTeamReport(fixture);

        assertThat(published.get("id")).isEqualTo(generated.get("id"));
        assertThat(published.get("status").asText()).isEqualTo("PUBLISHED");
        JsonNode viewed = json(mockMvc.perform(get(path(fixture.teamId()) + query).with(as(fixture.leader())).content(body))
                .andExpect(status().isOk()).andReturn());
        assertThat(viewed.get("members")).hasSize(1);
        assertThat(viewed.get("members").get(0)).isEqualTo(member(published, fixture.leader()));
    }

    @Test @DisplayName("세션·CSRF·식별자를 검사하고 팀원·다른 팀·다른 스페이스 관리자의 변경을 차단한다")
    void enforcesAccessAndRequestContracts() throws Exception {
        Fixture fixture = fixture("access", 2);
        UUID outsider = user("outsider");
        UUID otherManager = user("other-manager");
        spaceService.createSpace(otherManager, "다른 스페이스", null, NOW, NOW.plusDays(10));
        mockMvc.perform(get(path(fixture.teamId()))).andExpect(status().isUnauthorized());
        mockMvc.perform(post(bulkPath(fixture)).with(as(fixture.manager()))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        for (UUID actor : List.of(fixture.leader(), outsider, otherManager)) {
            mockMvc.perform(post(bulkPath(fixture)).with(as(actor)).with(csrf().asHeader()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        for (UUID actor : List.of(outsider, otherManager)) mockMvc.perform(get(path(fixture.teamId())).with(as(actor)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        for (String id : List.of("0", "-1", "invalid")) {
            mockMvc.perform(get("/api/teams/" + id + "/report").with(as(fixture.manager()))).andExpect(status().isBadRequest());
            mockMvc.perform(post("/api/spaces/" + id + "/reports/publish").with(as(fixture.manager())).with(csrf().asHeader())).andExpect(status().isBadRequest());
        }
        mockMvc.perform(get(path(Long.MAX_VALUE)).with(as(fixture.manager()))).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mockMvc.perform(post("/api/spaces/" + Long.MAX_VALUE + "/reports/publish").with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        generate(fixture);
        for (UUID actor : List.of(fixture.leader(), outsider, otherManager)) {
            mockMvc.perform(post(publishPath(fixture)).with(as(actor)).with(csrf().asHeader()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId())).isEqualTo("UNPUBLISHED");
    }

    @Test @DisplayName("MID·FINAL 회차가 없거나 아직 DB에 마감되지 않으면 리포트를 만들지 않는다")
    void requiresStoredClosedRounds() throws Exception {
        Fixture fixture = fixture("rounds", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");
        EvaluationRounds evaluation = openRounds(fixture, uniformScores(fixture, 3));
        submit(fixture, evaluation.finalRound(), uniformScores(fixture, 3), fixture.members());
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");
        mutableClock.set(evaluation.finalRound().closesAt());
        mockMvc.perform(get("/api/spaces/" + fixture.spaceId() + "/evaluation-rounds").with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[1].status").value("CLOSED"));
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM evaluation_rounds WHERE id=?", String.class, evaluation.finalRound().id())).isEqualTo("OPEN");
        evaluationRoundLifecycleWorker.processScheduledRounds();
        generate(fixture);
    }

    @Test @DisplayName("본인 팀이나 다른 팀에 미제출자가 있으면 스페이스의 리포트를 생성하지 않는다")
    void requiresSubmissionsFromEveryTeam() throws Exception {
        Fixture fixture = fixture("submissions", 2);
        UUID otherLeader = user("other-leader"), otherMember = user("other-member");
        for (UUID userId : List.of(otherLeader, otherMember)) spaceMembershipRepository.save(new SpaceMembership(fixture.spaceId(), userId, SpaceMemberRole.USER));
        Long otherTeam = teamService.createTeam(otherLeader, fixture.spaceId(), "다른 팀").id();
        teamMembershipRepository.save(new TeamMembership(otherTeam, fixture.spaceId(), otherMember, TeamMembershipStatus.APPROVED));
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        EvaluationRounds evaluation = openRounds(fixture, uniformScores(fixture, 3));
        submit(fixture, evaluation.finalRound(), uniformScores(fixture, 3), List.of(fixture.leader()));
        // 미제출자에게 저장된 응답이 있어도 최종 제출과 같게 취급하지 않는다.
        peerEvaluationService.saveResponse(fixture.members().get(1), evaluation.finalRound().id(), fixture.leader(), new SavePeerResponseRequest(score(3), null));
        mutableClock.set(evaluation.finalRound().closesAt());
        evaluationRoundLifecycleWorker.processScheduledRounds();
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");

        // 첫 팀의 제출이 완료돼도 다른 팀이 미제출이면 전체 생성이 차단된다.
        jdbcTemplate.update("UPDATE evaluation_round_participants SET submitted_at=? WHERE round_id=? AND team_id=? AND submitted_at IS NULL",
                evaluation.finalRound().closesAt().minusSeconds(1), evaluation.finalRound().id(), fixture.teamId());
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");
        mockMvc.perform(get(path(fixture.teamId())).with(as(otherLeader))).andExpect(status().isForbidden());
    }

    @Test @DisplayName("MID·FINAL 고정 구성원이 다르거나 고정 인원이 부족하면 결과를 저장하지 않는다")
    void rejectsInconsistentOrTooSmallFixedMembership() throws Exception {
        Fixture fixture = fixture("membership", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        EvaluationRounds evaluation = finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        UUID removed = fixture.members().get(1);
        jdbcTemplate.update("DELETE FROM evaluation_round_participants WHERE round_id=? AND user_id=?", evaluation.finalRound().id(), removed);
        expectGenerationError(fixture, "REPORT_INPUT_INCOMPLETE");
        jdbcTemplate.update("DELETE FROM evaluation_round_participants WHERE round_id=? AND user_id=?", evaluation.mid().id(), removed);
        expectGenerationError(fixture, "TEAM_TOO_SMALL");
    }

    @Test @DisplayName("완료 작업 원점수의 팀 합계가 0이면 균등배분하지 않고 계산 불가로 처리한다")
    void rejectsZeroTeamWork() throws Exception {
        Fixture fixture = fixture("empty-work", 2);
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        expectGenerationError(fixture, "REPORT_UNCALCULABLE");
    }

    @Test @DisplayName("최종 평가 시작 전에 완료되어 DONE인 작업만 집계한다")
    void limitsCompletedWorkToCutoff() throws Exception {
        Fixture fixture = fixture("cutoff", 3);
        ReadyTask before = completeTask(fixture, 1, Map.of(fixture.members().get(0), 100));
        ReadyTask exact = completeTask(fixture, 1, Map.of(fixture.members().get(1), 100));
        ReadyTask after = completeTask(fixture, 8, Map.of(fixture.members().get(2), 100));
        readyTask(fixture, 8, Map.of(fixture.members().get(2), 100));
        taskCommandService.createTask(fixture.leader(), fixture.teamId(), new CreateTaskRequest("미착수", "설명", 240, (NOW.plusDays(5)).minusDays(1), NOW.plusDays(5),
                List.of(new TaskAssigneeRequest(fixture.members().get(2), 100))));
        EvaluationRounds evaluation = finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        jdbcTemplate.update("UPDATE tasks SET completed_at=? WHERE id=?", evaluation.finalRound().opensAt().minusSeconds(1), before.taskId());
        jdbcTemplate.update("UPDATE tasks SET completed_at=? WHERE id=?", evaluation.finalRound().opensAt(), exact.taskId());
        jdbcTemplate.update("UPDATE tasks SET completed_at=? WHERE id=?", evaluation.finalRound().opensAt().plusNanos(1000), after.taskId());

        JsonNode report = generate(fixture);

        assertDecimal(member(report, fixture.members().get(0)).get("totalScore"), "88.0");
        assertDecimal(member(report, fixture.members().get(1)).get("totalScore"), "18.0");
        assertDecimal(member(report, fixture.members().get(2)).get("totalScore"), "18.0");
        JsonNode snapshot = jsonMapper.readTree(jdbcTemplate.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId()));
        assertThat(snapshot.get("tasks")).hasSize(1);
    }

    @Test @DisplayName("배포 이전에 시작한 최종 평가에는 기존 제출 마감까지의 완료 작업을 포함한다")
    void preservesReportCutoffForPreviouslyStartedFinalRound() throws Exception {
        // given
        Fixture fixture = fixture("legacy-cutoff", 2);
        ReadyTask completed = completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        EvaluationRoundResponse finalRound = finishRounds(fixture,
                uniformScores(fixture, 3), uniformScores(fixture, 3)).finalRound();
        jdbcTemplate.update("UPDATE evaluation_rounds SET legacy_report_cutoff=true WHERE id=?", finalRound.id());
        jdbcTemplate.update("UPDATE tasks SET completed_at=? WHERE id=?", finalRound.closesAt(), completed.taskId());

        // when
        JsonNode report = generate(fixture);

        // then
        assertThat(LocalDateTime.parse(report.get("cutoffAt").asText())).isEqualTo(finalRound.closesAt());
        assertDecimal(member(report, fixture.leader()).get("details").get("taskRatioPercent"), "100.0000");
    }

    @Test @DisplayName("평가자별로 다른 네 항목 점수를 같은 비중으로 합산해 MID·FINAL 절대 평점을 계산한다")
    void aggregatesDifferentScoresFromEachEvaluator() throws Exception {
        // given
        Fixture fixture = fixture("different-evaluators", 3);
        UUID first = fixture.members().get(0), second = fixture.members().get(1), third = fixture.members().get(2);
        completeTask(fixture, 1, Map.of(first, 100));
        mutableClock.set(NOW.plusHours(1));
        EvaluationRoundResponse mid = evaluationRoundService.create(fixture.manager(), fixture.spaceId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.MID, mutableClock.now(), mutableClock.now().plusHours(1)));
        EvaluationRoundResponse finalRound = evaluationRoundService.create(fixture.manager(), fixture.spaceId(),
                new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        processSchedulesAndGetRound(fixture.manager(), mid.id());
        submitByEvaluator(mid.id(), Map.of(
                first, Map.of(second, new PeerScores(4, 3, 2, 3), third, score(5)),
                second, Map.of(first, new PeerScores(5, 4, 3, 4), third, score(2)),
                third, Map.of(first, new PeerScores(1, 2, 3, 2), second, new PeerScores(2, 3, 4, 3))));
        mutableClock.set(mid.closesAt());
        processSchedulesAndGetRound(fixture.manager(), finalRound.id());
        submitByEvaluator(finalRound.id(), Map.of(
                first, Map.of(second, score(1), third, score(3)),
                second, Map.of(first, score(5), third, score(3)),
                third, Map.of(first, score(4), second, score(2))));
        mutableClock.set(finalRound.closesAt());
        evaluationRoundLifecycleWorker.processScheduledRounds();

        // when
        JsonNode report = generate(fixture);

        // MID 수신 합계는24:24:28, FINAL은36:12:24이고 각자8개 항목을 받는다.
        assertDecimal(member(report, first).get("details").get("midEvaluationAverage"), "3.0000");
        assertDecimal(member(report, second).get("details").get("midEvaluationAverage"), "3.0000");
        assertDecimal(member(report, third).get("details").get("midEvaluationAverage"), "3.5000");
        assertDecimal(member(report, first).get("details").get("finalEvaluationAverage"), "4.5000");
        assertDecimal(member(report, second).get("details").get("finalEvaluationAverage"), "1.5000");
        assertDecimal(member(report, third).get("details").get("finalEvaluationAverage"), "3.0000");
        assertDecimal(member(report, first).get("details").get("midCriteriaAverages").get("taskExecution"), "3.0000");
        assertDecimal(member(report, first).get("details").get("midCriteriaAverages").get("responsibility"), "3.0000");
        assertDecimal(member(report, first).get("details").get("midCriteriaAverages").get("collaboration"), "3.0000");
        assertDecimal(member(report, first).get("details").get("midCriteriaAverages").get("communication"), "3.0000");
        assertDecimal(member(report, first).get("totalScore"), "94.0");
        assertDecimal(member(report, second).get("totalScore"), "12.0");
        assertDecimal(member(report, third).get("totalScore"), "19.0");
        assertScoreDetails(report);
    }

    @Test @DisplayName("완료 후 수정·재완료한 작업은 최종 가중치로 한 번만 집계한다")
    void countsRecompletedTaskOnce() throws Exception {
        // given
        Fixture fixture = fixture("resubmitted", 2);
        UUID first = fixture.members().get(0), second = fixture.members().get(1);
        ReadyTask pending = readyTask(fixture, 1, Map.of(first, 100));
        changeStatus(first, pending.taskId(), TaskStatus.DONE);
        changeStatus(first, pending.taskId(), TaskStatus.REVISING);
        taskCommandService.updateTask(first, pending.taskId(), new UpdateTaskRequest(taskQueryService.getTask(first, pending.taskId()).task().version(),
                null, null, 90, null, null, null, null, null));
        changeStatus(first, pending.taskId(), TaskStatus.DONE);
        completeTask(fixture, 1, Map.of(second, 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));

        // when
        JsonNode report = generate(fixture);

        // then
        assertDecimal(member(report, first).get("details").get("taskRatioPercent"), "75.0000");
        assertDecimal(member(report, second).get("details").get("taskRatioPercent"), "25.0000");
        assertDecimal(member(report, first).get("totalScore"), "88.0");
        assertDecimal(member(report, second).get("totalScore"), "53.0");
        assertScoreDetails(report);
    }

    @Test @DisplayName("개인별 반영점수는 원본 분수로 합산한 뒤 최종 점수만 소수 첫째 자리로 반올림한다")
    void roundsIndependentScoresFromExactInputs() throws Exception {
        Fixture fixture = fixture("fractional-work", 2);
        UUID first = fixture.members().get(0), second = fixture.members().get(1);
        completeTask(fixture, 1, Map.of(first, 100));
        completeTask(fixture, 2, Map.of(second, 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));

        JsonNode report = generate(fixture);

        assertDecimal(member(report, first).get("details").get("taskScore"), "66.6667");
        assertDecimal(member(report, first).get("details").get("taskWeightedScore"), "46.6667");
        assertDecimal(member(report, first).get("totalScore"), "64.7");
        assertDecimal(member(report, second).get("totalScore"), "88.0");
        assertScoreDetails(report);
    }

    @ParameterizedTest @ValueSource(ints = {2, 3, 4, 5})
    @DisplayName("고정 인원별로 균등한 작업량은 모두 작업100점이며 종합점수 합계를100으로 제한하지 않는다")
    void awardsFullWorkScoreAtTeamAverage(int memberCount) throws Exception {
        Fixture fixture = fixture("equal-work", memberCount);
        for (UUID member : fixture.members()) completeTask(fixture, 1, Map.of(member, 100));
        finishRounds(fixture, uniformScores(fixture, 5), uniformScores(fixture, 5));

        JsonNode report = generate(fixture);

        assertThat(report.get("evaluatedMemberCount").asInt()).isEqualTo(memberCount);
        for (JsonNode member : report.get("members")) {
            assertDecimal(member.get("totalScore"), "100.0");
            assertDecimal(member.get("details").get("taskScore"), "100.0000");
            assertDecimal(member.get("details").get("midEvaluationScore"), "100.0000");
            assertDecimal(member.get("details").get("finalEvaluationScore"), "100.0000");
        }
    }

    @Test @DisplayName("동시 생성은 하나의 ID를 반환하고 동시 공개도 공개 시각과 감사 기록을 한 번 확정한다")
    void serializesConcurrentCreationAndPublication() throws Exception {
        Fixture fixture = fixture("concurrent", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        var executor = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            var first = executor.submit(() -> { start.await(); return mockMvc.perform(post(bulkPath(fixture)).with(as(fixture.manager())).with(csrf().asHeader())).andReturn(); });
            var second = executor.submit(() -> { start.await(); return mockMvc.perform(post(bulkPath(fixture)).with(as(fixture.manager())).with(csrf().asHeader())).andReturn(); });
            MvcResult firstResult = first.get(10, TimeUnit.SECONDS), secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(List.of(firstResult.getResponse().getStatus(), secondResult.getResponse().getStatus())).containsExactly(200, 200);
            JsonNode generated = json(firstResult);
            assertThat(json(secondResult)).isEqualTo(generated);
            assertThat(generated.get("teams").get(0).get("reportId").asLong())
                    .isEqualTo(getTeamReport(fixture).get("id").asLong());
            CyclicBarrier publicationStart = new CyclicBarrier(2);
            var publishFirst = executor.submit(() -> { publicationStart.await(); return publish(fixture); });
            var publishSecond = executor.submit(() -> { publicationStart.await(); return publish(fixture); });
            assertThat(publishFirst.get(10, TimeUnit.SECONDS)).isEqualTo(publishSecond.get(10, TimeUnit.SECONDS));
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM contribution_reports", Integer.class)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE target_type='CONTRIBUTION_REPORT'", Integer.class)).isEqualTo(2);
        } finally { executor.shutdownNow(); }
    }

    @Test @DisplayName("최종 평가 시작 직전의 완료 트랜잭션을 기다려 개방하고 리포트에 포함한다")
    void waitsForCompletionCommitBeforeOpeningFinal() throws Exception {
        Fixture fixture = fixture("completion-race", 2);
        completeTask(fixture, 1, Map.of(fixture.members().get(1), 100));
        ReadyTask pending = readyTask(fixture, 3, Map.of(fixture.leader(), 100));
        // given
        EvaluationRounds evaluation = closeMidAndScheduleFinal(fixture, uniformScores(fixture, 3));
        mutableClock.set(evaluation.finalRound().opensAt().minusSeconds(1));
        CountDownLatch completionStored = new CountDownLatch(1), commit = new CountDownLatch(1), openingStarted = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var completion = executor.submit(() -> new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                changeStatus(pending.assignee(), pending.taskId(), TaskStatus.DONE);
                completionStored.countDown();
                try { if (!commit.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("완료 커밋 대기 시간 초과"); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
            }));
            assertThat(completionStored.await(10, TimeUnit.SECONDS)).isTrue();
            // when
            mutableClock.set(evaluation.finalRound().opensAt());
            var opening = executor.submit(() -> {
                openingStarted.countDown();
                return processSchedulesAndGetRound(fixture.manager(), evaluation.finalRound().id());
            });
            assertThat(openingStarted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> opening.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            commit.countDown();
            completion.get(10, TimeUnit.SECONDS);
            // then
            EvaluationRoundResponse opened = opening.get(10, TimeUnit.SECONDS);
            assertThat(opened.status()).isEqualTo(EvaluationRoundStatus.OPEN);
            mutableClock.set(opened.closesAt().minusSeconds(1));
            submit(fixture, opened, uniformScores(fixture, 3), fixture.members());
            mutableClock.set(opened.closesAt());
            evaluationRoundLifecycleWorker.processScheduledRounds();
            JsonNode report = generate(fixture);
            assertDecimal(member(report, fixture.leader()).get("details").get("taskRatioPercent"), "75.0000");
            assertDecimal(member(report, fixture.members().get(1)).get("details").get("taskRatioPercent"), "25.0000");
        } finally { commit.countDown(); executor.shutdownNow(); }
    }

    @Test @DisplayName("최초 공개는 해당 팀 필수 입력을 확인하며 실패 시 상태·시각·계산 결과를 바꾸지 않는다")
    void rejectsPublicationWithoutCompleteInputsAtomically() throws Exception {
        Fixture fixture = fixture("publication", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        EvaluationRounds evaluation = finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode generated = generate(fixture);
        jdbcTemplate.update("UPDATE evaluation_round_participants SET submitted_at=NULL WHERE round_id=? AND user_id=?", evaluation.finalRound().id(), fixture.leader());
        var before = jdbcTemplate.queryForList("SELECT * FROM contribution_reports");
        Integer activityCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Integer.class);

        mockMvc.perform(post(publishPath(fixture)).with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_PUBLICATION_BLOCKED"));

        assertThat(jdbcTemplate.queryForList("SELECT * FROM contribution_reports")).isEqualTo(before);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Integer.class)).isEqualTo(activityCount);
        assertThat(json(mockMvc.perform(get(path(fixture.teamId())).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn())).isEqualTo(generated);
    }

    @Test @DisplayName("관리자가 지정한 비율을 계산·공개 근거로 보존하고 생성 후에는 변경할 수 없다")
    void appliesAndPreservesSpaceReportWeights() throws Exception {
        Fixture fixture = fixture("weights", 3);
        UUID first = fixture.members().get(0), second = fixture.members().get(1), third = fixture.members().get(2);
        completeTask(fixture, 5, Map.of(first, 60, second, 40));
        finishRounds(fixture,
                Map.of(first, new PeerScores(5, 4, 3, 4), second, new PeerScores(3, 2, 4, 3), third, score(3)),
                Map.of(first, score(5), second, score(4), third, score(1)));
        mockMvc.perform(get("/api/spaces/{id}", fixture.spaceId()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights").value(nullValue()));
        String weights = "{\"taskPercent\":50,\"midPercent\":20,\"finalPercent\":30}";

        JsonNode generated = generateAndReadTeamReport(fixture, weights);

        assertThat(generated.get("weights")).isEqualTo(jsonMapper.readTree(weights));
        assertDecimal(member(generated, first).get("totalScore"), "96.0");
        assertDecimal(member(generated, second).get("totalScore"), "86.0");
        assertDecimal(member(generated, third).get("totalScore"), "18.0");
        assertScoreDetails(generated);
        assertThat(member(generated, first).get("details").get("taskWeightedScore").decimalValue())
                .isEqualByComparingTo("50.0000");
        mockMvc.perform(get("/api/spaces/{id}", fixture.spaceId()).with(as(fixture.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights.taskPercent").value(50));
        generateWithWeights(fixture, "{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":20}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_WEIGHTS_LOCKED"));
        assertThat(generate(fixture)).isEqualTo(generated);
        JsonNode published = publish(fixture);
        assertThat(published.get("weights")).isEqualTo(generated.get("weights"));
        mockMvc.perform(get(path(fixture.teamId())).with(as(fixture.leader())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.weights.finalPercent").value(30));
    }

    @ParameterizedTest @ValueSource(strings = {
            "{}", "{\"taskPercent\":100,\"midPercent\":0}",
            "{\"taskPercent\":null,\"midPercent\":10,\"finalPercent\":20}",
            "{\"taskPercent\":-1,\"midPercent\":1,\"finalPercent\":100}",
            "{\"taskPercent\":101,\"midPercent\":0,\"finalPercent\":0}",
            "{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":19}",
            "{\"taskPercent\":0,\"midPercent\":0,\"finalPercent\":0}",
            "{\"taskPercent\":70.5,\"midPercent\":10,\"finalPercent\":20}",
            "{\"taskPercent\":\"70\",\"midPercent\":10,\"finalPercent\":20}"
    }) @DisplayName("반영 비율은 세 정수의 범위와 합계100을 충족해야 하며 실패하면 확정되지 않는다")
    void rejectsInvalidReportWeights(String weights) throws Exception {
        Fixture fixture = fixture("invalid-weights", 2);

        generateWithWeights(fixture, weights).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mockMvc.perform(get("/api/spaces/{id}", fixture.spaceId()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights").value(nullValue()));
    }

    @Test @DisplayName("실패한 생성은 비율을 확정하지 않고 작업 비중0이면 완료 작업 없이도 제출한 평가로 계산한다")
    void confirmsWeightsOnlyOnSuccessAndSupportsZeroWorkWeight() throws Exception {
        Fixture fixture = fixture("zero-weights", 2);
        String weights = "{\"taskPercent\":0,\"midPercent\":0,\"finalPercent\":100}";
        generateWithWeights(fixture, weights).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPORT_INPUT_INCOMPLETE"));
        mockMvc.perform(get("/api/spaces/{id}", fixture.spaceId()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights").value(nullValue()));
        finishRounds(fixture, uniformScores(fixture, 3),
                Map.of(fixture.leader(), score(4), fixture.members().get(1), score(1)));

        JsonNode generated = generateAndReadTeamReport(fixture, weights);

        assertDecimal(member(generated, fixture.leader()).get("totalScore"), "80.0");
        assertThat(member(generated, fixture.leader()).get("details").get("taskRatioPercent").isNull()).isTrue();
        assertThat(member(generated, fixture.leader()).get("details").get("taskScore").isNull()).isTrue();
        assertDecimal(member(generated, fixture.leader()).get("details").get("taskWeightedScore"), "0.0000");
        assertDecimal(member(generated, fixture.leader()).get("details").get("midWeightedScore"), "0.0000");
        assertScoreDetails(generated);
    }

    @ParameterizedTest @CsvSource({"100,0,0,100.0", "0,100,0,40.0", "0,0,100,80.0"})
    @DisplayName("한 항목만100퍼센트로 선택하면 해당 항목의100점 환산 결과를 사용한다")
    void supportsEachComponentAsTheOnlyScoreSource(int taskPercent, int midPercent, int finalPercent,
                                                         String expectedScore) throws Exception {
        Fixture fixture = fixture("single-component", 2);
        UUID first = fixture.leader(), second = fixture.members().get(1);
        completeTask(fixture, 1, Map.of(first, 60, second, 40));
        finishRounds(fixture, Map.of(first, score(2), second, score(3)),
                Map.of(first, score(4), second, score(1)));
        String weights = jsonMapper.writeValueAsString(Map.of("taskPercent", taskPercent,
                "midPercent", midPercent, "finalPercent", finalPercent));

        JsonNode generated = generateAndReadTeamReport(fixture, weights);

        assertDecimal(member(generated, first).get("totalScore"), expectedScore);
        assertScoreDetails(generated);
    }

    @Test @DisplayName("서로 다른 스페이스는 독립적인 비율을 사용하고 다른 스페이스 관리자는 비율을 확정할 수 없다")
    void isolatesPoliciesAndManagerAuthorityBySpace() throws Exception {
        Fixture first = fixture("weight-space-one", 2), second = fixture("weight-space-two", 2);
        completeTask(first, 1, Map.of(first.leader(), 100));
        completeTask(second, 1, Map.of(second.leader(), 100));
        String firstWeights = "{\"taskPercent\":80,\"midPercent\":20,\"finalPercent\":0}";
        String secondWeights = "{\"taskPercent\":0,\"midPercent\":100,\"finalPercent\":0}";
        mockMvc.perform(post(bulkPath(first)).with(as(second.manager())).with(csrf().asHeader())
                        .contentType("application/json").content(firstWeights))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        finishRounds(first, uniformScores(first, 3), uniformScores(first, 3));
        JsonNode firstReport = generateAndReadTeamReport(first, firstWeights);
        mockMvc.perform(get("/api/spaces/{id}", second.spaceId()).with(as(second.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportWeights").value(nullValue()));
        finishRounds(second, uniformScores(second, 3), uniformScores(second, 3));
        JsonNode secondReport = generateAndReadTeamReport(second, secondWeights);
        assertThat(firstReport.get("weights")).isEqualTo(jsonMapper.readTree(firstWeights));
        assertThat(secondReport.get("weights")).isEqualTo(jsonMapper.readTree(secondWeights));
    }

    @Test @DisplayName("같은 스페이스에서 서로 다른 비율의 일괄 생성이 동시에 요청되면 한 비율만 확정된다")
    void sharesOneConfirmedPolicyAcrossConcurrentSpaceRequests() throws Exception {
        Fixture first = fixture("shared-weights", 2);
        List<UUID> otherMembers = List.of(user("shared-other-leader"), user("shared-other-member"));
        otherMembers.forEach(userId -> spaceMembershipRepository.save(new SpaceMembership(first.spaceId(), userId, SpaceMemberRole.USER)));
        Long otherTeamId = teamService.createTeam(otherMembers.get(0), first.spaceId(), "다른 팀").id();
        teamMembershipRepository.save(new TeamMembership(otherTeamId, first.spaceId(), otherMembers.get(1), TeamMembershipStatus.APPROVED));
        Fixture second = new Fixture("shared-other", first.manager(), first.spaceId(), otherTeamId, otherMembers);
        completeTask(first, 1, Map.of(first.leader(), 100));
        completeTask(second, 1, Map.of(second.leader(), 100));
        mutableClock.set(NOW.plusHours(1));
        var mid = evaluationRoundService.create(first.manager(), first.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.MID, mutableClock.now(), mutableClock.now().plusHours(1)));
        var finalRound = evaluationRoundService.create(first.manager(), first.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        processSchedulesAndGetRound(first.manager(), mid.id());
        for (Fixture team : List.of(first, second)) submit(team, mid, uniformScores(team, 3), team.members());
        mutableClock.set(mid.closesAt());
        processSchedulesAndGetRound(first.manager(), finalRound.id());
        for (Fixture team : List.of(first, second)) submit(team, finalRound, uniformScores(team, 3), team.members());
        mutableClock.set(finalRound.closesAt());
        evaluationRoundLifecycleWorker.processScheduledRounds();
        var executor = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            var left = executor.submit(() -> { start.await(); return generateWithWeights(first,
                    "{\"taskPercent\":80,\"midPercent\":10,\"finalPercent\":10}").andReturn(); });
            var right = executor.submit(() -> { start.await(); return generateWithWeights(second,
                    "{\"taskPercent\":60,\"midPercent\":20,\"finalPercent\":20}").andReturn(); });
            var leftResult = left.get(10, TimeUnit.SECONDS);
            var rightResult = right.get(10, TimeUnit.SECONDS);
            assertThat(List.of(leftResult.getResponse().getStatus(), rightResult.getResponse().getStatus()))
                    .containsExactlyInAnyOrder(200, 409);
            JsonNode created = json(leftResult.getResponse().getStatus() == 200 ? leftResult : rightResult);
            JsonNode conflict = json(leftResult.getResponse().getStatus() == 409 ? leftResult : rightResult);
            assertThat(conflict.get("code").asText()).isEqualTo("REPORT_WEIGHTS_LOCKED");
            assertThat(created.get("generatedTeamCount").asInt()).isEqualTo(2);
            for (Fixture team : List.of(first, second)) {
                JsonNode report = getTeamReport(team);
                assertThat(report.get("weights")).isEqualTo(created.get("weights"));
                assertScoreDetails(report);
            }
        } finally { executor.shutdownNow(); }
    }
    private JsonNode generateAndReadTeamReport(Fixture fixture, String weights) throws Exception {
        generateWithWeights(fixture, weights).andExpect(status().isOk());
        return getTeamReport(fixture);
    }

    private ResultActions generateWithWeights(Fixture fixture, String weights) throws Exception {
        return mockMvc.perform(post(bulkPath(fixture)).with(as(fixture.manager())).with(csrf().asHeader())
                .contentType("application/json").content(weights));
    }

    private void expectGenerationError(Fixture fixture, String code) throws Exception {
        mockMvc.perform(post(bulkPath(fixture)).with(as(fixture.manager())).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(code));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM contribution_reports", Integer.class)).isZero();
    }

    @ParameterizedTest @ValueSource(ints = {1, 5})
    @DisplayName("다른 팀원의 수신 점수가 바뀌어도 본인의 절대 평점과 종합점수는 변하지 않는다")
    void evaluatesPeerScoresIndependentlyOfOtherRecipients(int otherScore) throws Exception {
        Fixture fixture = fixture("independent-peer", 3);
        UUID owner = fixture.leader();
        Map<UUID, PeerScores> mid = new HashMap<>(uniformScores(fixture, otherScore));
        Map<UUID, PeerScores> finalScores = new HashMap<>(uniformScores(fixture, otherScore));
        mid.put(owner, score(3));
        finalScores.put(owner, score(4));
        finishRounds(fixture, mid, finalScores);

        JsonNode report = generateAndReadTeamReport(fixture,
                "{\"taskPercent\":0,\"midPercent\":50,\"finalPercent\":50}");

        assertDecimal(member(report, owner).get("details").get("midEvaluationAverage"), "3.0000");
        assertDecimal(member(report, owner).get("details").get("finalEvaluationAverage"), "4.0000");
        assertDecimal(member(report, owner).get("totalScore"), "70.0");
    }

    @Test @DisplayName("반영 비율이0이어도 필수 동료 평가의 최종 제출을 생략할 수 없다")
    void requiresSubmissionsForZeroWeightedRounds() throws Exception {
        Fixture fixture = fixture("required-submission", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        EvaluationRounds rounds = finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        jdbcTemplate.update("UPDATE evaluation_round_participants SET submitted_at=null WHERE round_id=? AND user_id=?",
                rounds.mid().id(), fixture.leader());

        generateWithWeights(fixture, "{\"taskPercent\":100,\"midPercent\":0,\"finalPercent\":0}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_INPUT_INCOMPLETE"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM contribution_reports", Integer.class)).isZero();
    }

    @Test @DisplayName("원점수의 반올림 경계는 HALF_UP을 적용하고 다른 사람에게 점수를 분배하지 않는다")
    void roundsHalfUpAtTheFinalScoreBoundary() throws Exception {
        Fixture fixture = fixture("half-up", 3);
        completeTask(fixture, 3, Map.of(fixture.leader(), 100));
        Map<UUID, PeerScores> mid = uniformScores(fixture, 3);
        EvaluationRounds rounds = finishRounds(fixture, mid, uniformScores(fixture, 3));
        UUID evaluator = fixture.members().get(1);
        jdbcTemplate.update("UPDATE peer_evaluations SET scores_json=CAST(? AS jsonb) WHERE round_id=? AND evaluator_id=? AND target_id=?",
                "{\"taskExecution\":4,\"responsibility\":3,\"collaboration\":3,\"communication\":3}",
                rounds.mid().id(), evaluator, fixture.leader());

        JsonNode report = generate(fixture);

        // MID 25/8점 → 62.5점, 작업70 + MID6.25 + FINAL12 = 88.25점.
        assertDecimal(member(report, fixture.leader()).get("details").get("midEvaluationAverage"), "3.1250");
        assertDecimal(member(report, fixture.leader()).get("details").get("midWeightedScore"), "6.2500");
        assertDecimal(member(report, fixture.leader()).get("totalScore"), "88.3");
        assertDecimal(member(report, fixture.members().get(1)).get("totalScore"), "18.0");
    }

    private void assertScoreDetails(JsonNode report) {
        for (JsonNode member : report.get("members")) {
            assertThat(member.get("totalScore").decimalValue()).isBetween(BigDecimal.ZERO, new BigDecimal("100"));
            JsonNode details = member.get("details");
            assertThat(details.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                    "taskRatioPercent", "taskScore", "midEvaluationAverage", "midCriteriaAverages", "midEvaluationScore",
                    "finalEvaluationAverage", "finalCriteriaAverages", "finalEvaluationScore", "taskWeightedScore",
                    "midWeightedScore", "finalWeightedScore");
        }
    }

}
