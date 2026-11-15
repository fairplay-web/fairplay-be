package com.fairplay.report;

import com.fairplay.report.entity.ReportWeights;
import com.fairplay.team.service.TeamLeaveService;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReportWorkloadSummaryIntegrationTest extends ReportIntegrationSupport {
    @Autowired TeamLeaveService teamLeaveService;

    @Test @DisplayName("완료 작업량 61·27·12 비중과 평균 대비 183%를 제공하고 작업 점수 상한은 유지한다")
    void exposesSnapshotWorkSharesWithoutCappingAverageComparison() throws Exception {
        Fixture fixture = fixture("workload-shares", 3);
        UUID first = fixture.leader(), second = fixture.members().get(1), third = fixture.members().get(2);
        completeTask(fixture, 100, Map.of(first, 61, second, 27, third, 12));
        EvaluationRounds evaluation = finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode generated = generate(fixture);
        JsonNode summary = generated.get("workloadSummary");
        assertThat(LocalDateTime.parse(generated.get("cutoffAt").asText())).isEqualTo(evaluation.finalRound().closesAt());
        assertDecimal(summary.get("equalSharePercent"), "33.3333");
        assertDecimal(summary.get("formerMemberCompletedWorkSharePercent"), "0.0000");
        assertShare(summary, first, "61.0000", "183.0000");
        assertShare(summary, second, "27.0000", "81.0000");
        assertShare(summary, third, "12.0000", "36.0000");
        assertDecimal(member(generated, first).get("details").get("taskScore"), "100.0000");
        publish(fixture, generated.get("id").asLong());
        JsonNode viewed = report(fixture, first);
        assertThat(viewed.get("workloadSummary")).isEqualTo(summary);
        assertThat(viewed.get("members")).hasSize(1);
        assertThat(viewed.get("members").get(0).get("userId").asText()).isEqualTo(first.toString());
        for (JsonNode entry : summary.get("members")) {
            assertThat(entry.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                    "userId", "name", "completedWorkSharePercent", "relativeToTeamAveragePercent");
        }
        assertThat(viewed.toString()).doesNotContain(PRIVATE_REASON, PRIVATE_CONTRIBUTION, "midCriteriaTotals", "finalCriteriaTotals", "evaluatorId");
    }

    @Test @DisplayName("동일 작업량은 비중을 반올림해 재계산하지 않고 정확히 팀 평균 대비 100%를 반환한다")
    void calculatesAverageComparisonFromOriginalUnits() throws Exception {
        Fixture fixture = fixture("workload-equal", 3);
        for (UUID memberId : fixture.members()) completeTask(fixture, 1, Map.of(memberId, 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode summary = generate(fixture).get("workloadSummary");
        for (UUID memberId : fixture.members()) assertShare(summary, memberId, "33.3333", "100.0000");
    }

    @Test @DisplayName("작업 반영 비율이 0이어도 저장된 완료 작업량으로 비중과 평균 비교를 제공한다")
    void providesWorkloadWhenTaskScoreWeightIsZero() throws Exception {
        Fixture fixture = fixture("workload-no-task-weight", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode generated = generateWithWeights(fixture, new ReportWeights(0, 50, 50));
        assertShare(generated.get("workloadSummary"), fixture.leader(), "100.0000", "200.0000");
        assertShare(generated.get("workloadSummary"), fixture.members().get(1), "0.0000", "0.0000");
        assertDecimal(member(generated, fixture.leader()).get("details").get("taskWeightedScore"), "0.0000");
    }

    @Test @DisplayName("팀 완료 작업량이 0이면 모든 비중과 평균 비교는 null이며 균등 기준만 제공한다")
    void returnsNullForUndefinedRatios() throws Exception {
        Fixture fixture = fixture("workload-empty", 3);
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode summary = generateWithWeights(fixture, new ReportWeights(0, 50, 50)).get("workloadSummary");
        assertDecimal(summary.get("equalSharePercent"), "33.3333");
        assertThat(summary.get("formerMemberCompletedWorkSharePercent").isNull()).isTrue();
        assertThat(summary.get("members")).hasSize(3);
        for (JsonNode entry : summary.get("members")) {
            assertThat(entry.get("completedWorkSharePercent").isNull()).isTrue();
            assertThat(entry.get("relativeToTeamAveragePercent").isNull()).isTrue();
        }
    }

    @Test @DisplayName("리포트 생성 후 작업·배분·회원 이름이 바뀌어도 마감 기준 요약과 저장 결과를 보존한다")
    void preservesStoredCutoffWorkload() throws Exception {
        Fixture fixture = fixture("workload-frozen", 2);
        ReadyTask completed = completeTask(fixture, 5, Map.of(fixture.leader(), 60, fixture.members().get(1), 40));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode generated = generate(fixture);
        publish(fixture, generated.get("id").asLong());
        JsonNode before = report(fixture, fixture.leader());
        String stored = jdbcTemplate.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId());
        jdbcTemplate.update("UPDATE tasks SET weight=100, status='REVISING', completed_at=NULL WHERE id=?", completed.taskId());
        jdbcTemplate.update("UPDATE task_assignments SET allocation_percent=50 WHERE task_id=?", completed.taskId());
        jdbcTemplate.update("UPDATE users SET name='현재 바뀐 이름' WHERE id=?", fixture.leader());
        assertThat(report(fixture, fixture.leader()).get("workloadSummary")).isEqualTo(before.get("workloadSummary"));
        jdbcTemplate.update("UPDATE deliverables SET task_id=NULL WHERE task_id=?", completed.taskId());
        jdbcTemplate.update("DELETE FROM task_assignments WHERE task_id=?", completed.taskId());
        jdbcTemplate.update("DELETE FROM tasks WHERE id=?", completed.taskId());
        assertThat(report(fixture, fixture.manager()).get("workloadSummary")).isEqualTo(before.get("workloadSummary"));
        assertThat(jdbcTemplate.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId())).isEqualTo(stored);
    }

    @Test @DisplayName("탈퇴자의 완료 작업량은 별도 비중으로 보존하며 고정 평가 참여자에게 재분배하지 않는다")
    void preservesFormerMembersWorkShare() throws Exception {
        Fixture original = fixture("workload-former", 3);
        UUID departing = original.members().get(2);
        completeTask(original, 5, Map.of(original.leader(), 30, departing, 70));
        teamLeaveService.leaveTeam(departing, original.teamId(), null);
        Fixture active = new Fixture(original.prefix(), original.manager(), original.spaceId(), original.teamId(), original.members().subList(0, 2));
        finishRounds(active, uniformScores(active, 3), uniformScores(active, 3));
        JsonNode generated = generate(active);
        JsonNode summary = generated.get("workloadSummary");
        assertThat(summary.get("members")).hasSize(2);
        assertDecimal(summary.get("equalSharePercent"), "50.0000");
        assertDecimal(summary.get("formerMemberCompletedWorkSharePercent"), "70.0000");
        assertShare(summary, active.leader(), "30.0000", "60.0000");
        assertShare(summary, active.members().get(1), "0.0000", "0.0000");
        assertThat(summary.toString()).doesNotContain(departing.toString());
    }

    @Test @DisplayName("일반 팀원은 공개 후에만 요약을 조회하며 외부 사용자와 타인 평가 원문 접근은 차단한다")
    void keepsPublicationAndAccessRules() throws Exception {
        Fixture fixture = fixture("workload-access", 2);
        Fixture other = fixture("workload-other", 2);
        completeTask(fixture, 1, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode generated = generate(fixture);
        mockMvc.perform(get(path(fixture.teamId())).with(as(fixture.leader()))).andExpect(status().isOk()).andExpect(content().string("null"));
        assertThat(report(fixture, fixture.manager()).get("workloadSummary").get("members")).hasSize(2);
        mockMvc.perform(get(path(fixture.teamId()))).andExpect(status().isUnauthorized());
        mockMvc.perform(get(path(fixture.teamId())).with(as(other.leader()))).andExpect(status().isForbidden());
        mockMvc.perform(get(path(fixture.teamId())).with(as(other.manager()))).andExpect(status().isForbidden());
        publish(fixture, generated.get("id").asLong());
        assertThat(report(fixture, fixture.leader()).get("members")).hasSize(1);
        mockMvc.perform(get(path(fixture.teamId()) + "/evidence").param("userId", fixture.members().get(1).toString()).with(as(fixture.leader())))
                .andExpect(status().isForbidden());
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?", fixture.teamId(), fixture.leader());
        mockMvc.perform(get(path(fixture.teamId())).with(as(fixture.leader()))).andExpect(status().isForbidden());
    }

    private JsonNode report(Fixture fixture, UUID viewerId) throws Exception {
        return json(mockMvc.perform(get(path(fixture.teamId())).with(as(viewerId))).andExpect(status().isOk()).andReturn());
    }

    private JsonNode generateWithWeights(Fixture fixture, ReportWeights weights) throws Exception {
        return json(mockMvc.perform(post(path(fixture.teamId())).with(as(fixture.manager())).with(csrf().asHeader())
                .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(weights)))
                .andExpect(status().isCreated()).andReturn());
    }

    private void assertShare(JsonNode summary, UUID userId, String share, String relative) {
        JsonNode entry = member(summary, userId);
        assertDecimal(entry.get("completedWorkSharePercent"), share);
        assertDecimal(entry.get("relativeToTeamAveragePercent"), relative);
    }
}
