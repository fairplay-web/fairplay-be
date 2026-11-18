package com.fairplay.report;

import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SpaceReportIntegrationTest extends ReportIntegrationSupport {
    @Autowired TeamLifecycleGuard teamLifecycleGuard;

    @Test @DisplayName("전체 팀 리포트를 같은 비율로 생성·공개하고 반복 요청은 결과·시각·감사·알림을 보존한다")
    void bulkReportsAreAtomicAndIdempotent() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-success");
        Fixture first = allTeams.getFirst();
        for (Fixture team : allTeams) completeTask(team, 3, Map.of(team.leader(), 100));
        finishSpaceRounds(allTeams, false);
        String weights = "{\"taskPercent\":60,\"midPercent\":0,\"finalPercent\":40}";

        JsonNode generated = bulkGenerate(first, weights);
        assertThat(generated.get("totalTeamCount").asInt()).isEqualTo(2);
        assertThat(generated.get("generatedTeamCount").asInt()).isEqualTo(2);
        assertThat(generated.get("publishedTeamCount").asInt()).isZero();
        assertThat(generated.get("canPublish").asBoolean()).isTrue();
        assertThat(generated.get("weightsConfirmed").asBoolean()).isTrue();
        assertThat(generated.get("weights")).isEqualTo(jsonMapper.readTree(weights));
        assertThat(generated.get("teams")).allSatisfy(team -> {
            assertThat(team.get("reportStatus").asText()).isEqualTo("UNPUBLISHED");
            assertThat(team.get("publishedAt").isNull()).isTrue();
        });
        assertThat(bulkGenerate(first, null)).isEqualTo(generated);
        mockMvc.perform(post(bulkPath(first)).with(as(first.manager())).with(csrf())
                        .contentType("application/json").content("{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":20}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_WEIGHTS_LOCKED"));
        for (Fixture team : allTeams) {
            mockMvc.perform(get(path(team.teamId())).with(as(team.leader())))
                    .andExpect(status().isOk()).andExpect(content().string("null"));
        }
        JsonNode published = bulkPublish(first);
        assertThat(published.get("publishedTeamCount").asInt()).isEqualTo(2);
        assertThat(published.get("teams")).allSatisfy(team -> assertThat(team.get("publishedAt").isTextual()).isTrue());
        mutableClock.set(mutableClock.now().plusDays(1));
        assertThat(bulkPublish(first)).isEqualTo(published);
        assertThat(bulkGenerate(first, weights)).isEqualTo(published);
        assertThat(management(first)).isEqualTo(published);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM activity_logs WHERE action='CONTRIBUTION_REPORT_CREATED'", Long.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM activity_logs WHERE action='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isEqualTo(4);
        for (Fixture team : allTeams) {
            JsonNode report = json(mockMvc.perform(get(path(team.teamId())).with(as(team.leader())))
                    .andExpect(status().isOk()).andReturn());
            assertThat(report.get("status").asText()).isEqualTo("PUBLISHED");
            mockMvc.perform(get(path(team.teamId()) + "/evidence").with(as(team.leader())))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.tasks.length()").value(1));
        }
    }

    @Test @DisplayName("마지막 팀이 미제출이면 앞 팀 생성과 공통 비율·감사를 전부 롤백하고 현황에 사유를 표시한다")
    void bulkGenerationRollsBackAllTeamsWhenOneIsIncomplete() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-incomplete");
        Fixture first = allTeams.getFirst();
        for (Fixture team : allTeams) completeTask(team, 1, Map.of(team.leader(), 100));
        finishSpaceRounds(allTeams, true);

        JsonNode before = management(first);
        assertThat(before.get("canGenerate").asBoolean()).isFalse();
        assertThat(before.get("generationBlockReasons")).extracting(JsonNode::asText)
                .containsExactly("PEER_EVALUATIONS_INCOMPLETE");
        mockMvc.perform(post(bulkPath(first)).with(as(first.manager())).with(csrf())
                        .contentType("application/json").content("{\"taskPercent\":80,\"midPercent\":0,\"finalPercent\":20}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_INPUT_INCOMPLETE"));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM contribution_reports", Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT report_weights IS NULL FROM spaces WHERE id=?", Boolean.class, first.spaceId())).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM activity_logs WHERE action='CONTRIBUTION_REPORT_CREATED'", Long.class)).isZero();
        assertThat(management(first)).isEqualTo(before);
    }

    @Test @DisplayName("일괄 공개는 미생성·조건 미달 팀이 있으면 어느 팀도 공개하지 않는다")
    void bulkPublicationRequiresEveryTeamBeforePublishingAny() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-publication");
        Fixture first = allTeams.getFirst(), second = allTeams.get(1);
        for (Fixture team : allTeams) completeTask(team, 1, Map.of(team.leader(), 100));
        finishSpaceRounds(allTeams, false);
        mockMvc.perform(post(publishPath(first)).with(as(first.manager())).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORTS_NOT_GENERATED"));
        assertThat(management(first).get("publicationBlockReasons")).extracting(JsonNode::asText)
                .containsExactly("REPORT_NOT_GENERATED");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM contribution_reports WHERE status='PUBLISHED'", Long.class)).isZero();
        bulkGenerate(first, null);
        jdbcTemplate.update("UPDATE evaluation_round_participants SET submitted_at=NULL WHERE team_id=? AND user_id=?", second.teamId(), second.leader());
        JsonNode repeatedGeneration = bulkGenerate(first, null);
        assertThat(repeatedGeneration.get("canPublish").asBoolean()).isFalse();
        assertThat(repeatedGeneration.get("publicationBlockReasons")).extracting(JsonNode::asText)
                .containsExactly("PEER_EVALUATIONS_INCOMPLETE");
        mockMvc.perform(post(publishPath(first)).with(as(first.manager())).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_PUBLICATION_BLOCKED"));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM contribution_reports WHERE status='PUBLISHED'", Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isZero();
        assertThat(management(first).get("canPublish").asBoolean()).isFalse();
    }

    @Test @DisplayName("관리 현황은 미확정 기본 비율·마감 정리 대기·인원·구성 불일치·계산 불가를 읽기 전용으로 표시한다")
    void managementExplainsGenerationAndPublicationBlockReasons() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-reasons");
        Fixture first = allTeams.getFirst();
        JsonNode initial = management(first);
        assertThat(initial.get("weightsConfirmed").asBoolean()).isFalse();
        assertThat(initial.get("weights").get("taskPercent").asInt()).isEqualTo(70);
        assertThat(initial.get("generationBlockReasons")).extracting(JsonNode::asText).containsExactly("ROUNDS_NOT_CLOSED");
        finishSpaceRounds(allTeams, false);
        JsonNode noTasks = management(first);
        assertThat(noTasks.get("generationBlockReasons")).extracting(JsonNode::asText).containsExactly("REPORT_UNCALCULABLE");
        // 안내는 기본 비율 기준이다. 작업 비중0 요청은 실제 생성 시 별도로 검증한다.
        bulkGenerate(first, "{\"taskPercent\":0,\"midPercent\":50,\"finalPercent\":50}");
        jdbcTemplate.update("DELETE FROM contribution_reports");
        jdbcTemplate.update("DELETE FROM evaluation_round_participants WHERE user_id=? AND round_id IN (SELECT id FROM evaluation_rounds WHERE type='FINAL')", first.leader());
        JsonNode mismatched = management(first);
        assertThat(mismatched.get("generationBlockReasons")).extracting(JsonNode::asText)
                .contains("PARTICIPANTS_MISMATCH", "TEAM_TOO_SMALL");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM contribution_reports", Long.class)).isZero();
    }

    @Test @DisplayName("일괄 생성·공개 단계별 관리 현황은 팀별 차단 사유를 표시하고 데이터를 보존한다")
    void managementShowsBulkReportStagesWithoutModifyingData() throws Exception {
        // given
        List<Fixture> teams = twoTeams("bulk-management");
        Fixture first = teams.getFirst();
        completeTask(first, 1, Map.of(first.leader(), 100));
        finishSpaceRounds(teams, false);
        String roundsQuery = "SELECT to_jsonb(round)::text FROM evaluation_rounds round WHERE space_id=? ORDER BY id";
        String reportsQuery = """
                SELECT to_jsonb(report)::text FROM contribution_reports report
                JOIN teams team ON team.id=report.team_id WHERE team.space_id=? ORDER BY report.id
                """;
        List<String> roundsBefore = jdbcTemplate.queryForList(roundsQuery, String.class, first.spaceId());

        // when
        JsonNode beforeGeneration = management(first);

        // then
        assertThat(beforeGeneration.get("generatedTeamCount").asInt()).isZero();
        assertThat(beforeGeneration.get("canGenerate").asBoolean()).isFalse();
        assertThat(beforeGeneration.get("generationBlockReasons")).extracting(JsonNode::asText)
                .containsExactly("REPORT_UNCALCULABLE");
        assertThat(beforeGeneration.get("teams").get(0).get("canGenerate").asBoolean()).isTrue();
        assertThat(beforeGeneration.get("teams").get(1).get("generationBlockReasons")).extracting(JsonNode::asText)
                .containsExactly("REPORT_UNCALCULABLE");
        assertThat(beforeGeneration.get("teams")).allSatisfy(team ->
                assertThat(team.get("publicationBlockReasons")).extracting(JsonNode::asText)
                        .containsExactly("REPORT_NOT_GENERATED"));
        assertThat(jdbcTemplate.queryForList(reportsQuery, String.class, first.spaceId())).isEmpty();

        JsonNode generated = bulkGenerate(first, "{\"taskPercent\":0,\"midPercent\":50,\"finalPercent\":50}");
        assertThat(generated.get("generatedTeamCount").asInt()).isEqualTo(teams.size());
        assertThat(generated.get("publishedTeamCount").asInt()).isZero();
        List<String> generatedReports = jdbcTemplate.queryForList(reportsQuery, String.class, first.spaceId());
        assertThat(management(first)).isEqualTo(generated);
        assertThat(jdbcTemplate.queryForList(reportsQuery, String.class, first.spaceId())).isEqualTo(generatedReports);

        JsonNode published = bulkPublish(first);
        assertThat(published.get("publishedTeamCount").asInt()).isEqualTo(teams.size());
        List<String> publishedReports = jdbcTemplate.queryForList(reportsQuery, String.class, first.spaceId());
        assertThat(management(first)).isEqualTo(published);
        assertThat(jdbcTemplate.queryForList(reportsQuery, String.class, first.spaceId())).isEqualTo(publishedReports);
        assertThat(jdbcTemplate.queryForList(roundsQuery, String.class, first.spaceId())).isEqualTo(roundsBefore);
    }

    @Test @DisplayName("관리 현황과 일괄 생성·공개는 같은 스페이스 관리자·세션·CSRF·비율 계약을 지킨다")
    void bulkReportsEnforceHttpAndManagerContracts() throws Exception {
        Fixture fixture = fixture("bulk-auth", 2);
        Fixture other = fixture("bulk-other", 2);
        String path = bulkPath(fixture);
        mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
        for (UUID actor : List.of(fixture.leader(), other.manager(), user("bulk-outsider"))) {
            mockMvc.perform(get(path).with(as(actor))).andExpect(status().isForbidden());
            for (String suffix : List.of("", "/publish")) {
                mockMvc.perform(post(path + suffix).with(as(actor)).with(csrf())).andExpect(status().isForbidden());
            }
        }
        for (String suffix : List.of("", "/publish")) {
            mockMvc.perform(post(path + suffix).with(as(fixture.manager())))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
            mockMvc.perform(post("/api/spaces/999999/reports" + suffix).with(as(fixture.manager())).with(csrf()))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
        }
        mockMvc.perform(get("/api/spaces/999999/reports").with(as(fixture.manager()))).andExpect(status().isNotFound());
        for (String body : List.of("{}", "{\"taskPercent\":70,\"midPercent\":10}",
                "{\"taskPercent\":70.5,\"midPercent\":10,\"finalPercent\":20}",
                "{\"taskPercent\":\"70\",\"midPercent\":10,\"finalPercent\":20}",
                "{\"taskPercent\":101,\"midPercent\":0,\"finalPercent\":-1}",
                "{\"taskPercent\":70,\"midPercent\":10,\"finalPercent\":10}")) {
            mockMvc.perform(post(path).with(as(fixture.manager())).with(csrf()).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        UUID manager = user("empty-space-manager");
        Long emptySpace = spaceService.createSpace(manager, "빈 공간", null, NOW.minusDays(1), NOW.plusDays(10)).getId();
        mockMvc.perform(get("/api/spaces/{spaceId}/reports", emptySpace).with(as(manager)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalTeamCount").value(0))
                .andExpect(jsonPath("$.generationBlockReasons[0]").value("NO_TEAMS"));
        for (String suffix : List.of("", "/publish")) {
            mockMvc.perform(post("/api/spaces/" + emptySpace + "/reports" + suffix).with(as(manager)).with(csrf()))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_TEAMS_EMPTY"));
        }
    }

    @Test @DisplayName("관리자도 팀별 경로에서 리포트를 생성하거나 공개할 수 없다")
    void rejectsIndividualReportWrites() throws Exception {
        // given
        Fixture fixture = fixture("individual-report-write", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishSpaceRounds(List.of(fixture), false);

        // when / then
        mockMvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf()))
                .andExpect(status().isMethodNotAllowed());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM contribution_reports", Long.class)).isZero();

        JsonNode generated = generate(fixture);
        mockMvc.perform(post("/api/reports/{reportId}/publish", generated.get("id").asLong())
                        .with(as(fixture.manager())).with(csrf()))
                .andExpect(status().isNotFound());
        JsonNode after = getTeamReport(fixture);
        assertThat(after).isEqualTo(generated);
        assertThat(after.get("status").asText()).isEqualTo("UNPUBLISHED");
    }

    @Test @DisplayName("일괄 생성과 공개를 각각 동시에 요청해도 팀마다 결과·감사·알림은 한 번만 확정한다")
    void concurrentBulkRequestsAreIdempotent() throws Exception {
        List<Fixture> allTeams = twoTeams("bulk-concurrent");
        Fixture first = allTeams.getFirst();
        for (Fixture team : allTeams) completeTask(team, 1, Map.of(team.leader(), 100));
        finishSpaceRounds(allTeams, false);
        var executor = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier createStart = new CyclicBarrier(2);
            var all = executor.submit(() -> { createStart.await(); return bulkGenerate(first, null); });
            var repeated = executor.submit(() -> { createStart.await(); return bulkGenerate(first, null); });
            JsonNode generated = all.get(15, TimeUnit.SECONDS);
            assertThat(repeated.get(15, TimeUnit.SECONDS)).isEqualTo(generated);
            CyclicBarrier publishStart = new CyclicBarrier(2);
            var publishAll = executor.submit(() -> { publishStart.await(); return bulkPublish(first); });
            var publishAgain = executor.submit(() -> { publishStart.await(); return bulkPublish(first); });
            JsonNode published = publishAll.get(15, TimeUnit.SECONDS);
            assertThat(publishAgain.get(15, TimeUnit.SECONDS)).isEqualTo(published);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM contribution_reports", Long.class)).isEqualTo(2);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM activity_logs WHERE action='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isEqualTo(2);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type='CONTRIBUTION_REPORT_PUBLISHED'", Long.class)).isEqualTo(4);
        } finally { executor.shutdownNow(); }
    }

    @Test @DisplayName("팀 작업 잠금이 유지되는 동안에도 생성 재요청에 응답하고 저장된 전체 리포트를 공개한다")
    void returnsGeneratedReportsAndPublishesWhileTeamWorkLockIsHeld() throws Exception {
        // given
        List<Fixture> teams = twoTeams("bulk-publish-with-team-work");
        Fixture first = teams.getFirst();
        for (Fixture team : teams) completeTask(team, 1, Map.of(team.leader(), 100));
        finishSpaceRounds(teams, false);
        JsonNode generated = bulkGenerate(first, null);

        CountDownLatch teamWorkLocked = new CountDownLatch(1);
        CountDownLatch releaseTeamWork = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var teamWork = executor.submit(() -> new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                teamLifecycleGuard.acquireSharedTeamLock(first.teamId());
                teamWorkLocked.countDown();
                try {
                    if (!releaseTeamWork.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("팀 작업 잠금 해제 대기 시간 초과");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }));
            try {
                assertThat(teamWorkLocked.await(10, TimeUnit.SECONDS)).isTrue();

                // when
                var repeated = executor.submit(() -> bulkGenerate(first, null));
                JsonNode regenerated = repeated.get(10, TimeUnit.SECONDS);
                var publication = executor.submit(() -> bulkPublish(first));
                JsonNode published = publication.get(10, TimeUnit.SECONDS);

                // then
                assertThat(regenerated).isEqualTo(generated);
                assertThat(published.get("publishedTeamCount").asInt()).isEqualTo(teams.size());
                assertThat(published.get("teams")).allSatisfy(team ->
                        assertThat(team.get("reportStatus").asText()).isEqualTo("PUBLISHED"));
            } finally {
                releaseTeamWork.countDown();
            }
            teamWork.get(10, TimeUnit.SECONDS);
        }
    }

    private List<Fixture> twoTeams(String prefix) {
        Fixture first = fixture(prefix, 2);
        List<UUID> members = List.of(user(prefix + "-other0"), user(prefix + "-other1"));
        members.forEach(userId -> spaceMembershipRepository.save(new SpaceMembership(first.spaceId(), userId, SpaceMemberRole.USER)));
        Long teamId = teamService.createTeam(members.getFirst(), first.spaceId(), "두 번째 팀").id();
        teamMembershipRepository.save(new TeamMembership(teamId, first.spaceId(), members.get(1), TeamMembershipStatus.APPROVED));
        return List.of(first, new Fixture(prefix + "-other", first.manager(), first.spaceId(), teamId, members));
    }

    private void finishSpaceRounds(List<Fixture> allTeams, boolean omitSecondTeamMidSubmission) {
        Fixture first = allTeams.getFirst();
        mutableClock.set(NOW.plusHours(1));
        var mid = evaluationRoundService.create(first.manager(), first.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.MID, mutableClock.now(), mutableClock.now().plusHours(1)));
        var finalRound = evaluationRoundService.create(first.manager(), first.spaceId(), new CreateEvaluationRoundRequest(EvaluationRoundType.FINAL, mid.closesAt(), mid.closesAt().plusHours(1)));
        processSchedulesAndGetRound(first.manager(), mid.id());
        for (Fixture team : allTeams) {
            if (!omitSecondTeamMidSubmission || team == first) submit(team, mid, uniformScores(team, 3), team.members());
        }
        mutableClock.set(mid.closesAt());
        processSchedulesAndGetRound(first.manager(), finalRound.id());
        for (Fixture team : allTeams) submit(team, finalRound, uniformScores(team, 3), team.members());
        mutableClock.set(finalRound.closesAt());
        evaluationRoundLifecycleWorker.processScheduledRounds();
    }

    private JsonNode management(Fixture fixture) throws Exception {
        return json(mockMvc.perform(get(bulkPath(fixture)).with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
    }

    private JsonNode bulkGenerate(Fixture fixture, String weights) throws Exception {
        var request = post(bulkPath(fixture)).with(as(fixture.manager())).with(csrf());
        if (weights != null) request.contentType("application/json").content(weights);
        return json(mockMvc.perform(request).andExpect(status().isOk()).andReturn());
    }

    private JsonNode bulkPublish(Fixture fixture) throws Exception {
        return json(mockMvc.perform(post(publishPath(fixture)).with(as(fixture.manager())).with(csrf()))
                .andExpect(status().isOk()).andReturn());
    }

}
