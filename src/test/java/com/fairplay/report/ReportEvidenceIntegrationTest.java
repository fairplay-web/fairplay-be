package com.fairplay.report;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReportEvidenceIntegrationTest extends ReportIntegrationSupport {
    @Test @DisplayName("기여 근거는 공개 전 관리자와 공개 후 본인에게만 제공하고 다른 대상과 스페이스 조회를 차단한다")
    void evidenceAccessContract() throws Exception {
        Fixture fixture = fixture("evidence-access", 3);
        Fixture differentSpace = fixture("evidence-other-space", 2);
        UUID owner = fixture.leader(), other = fixture.members().get(1);
        completeTask(fixture, 5, Map.of(owner, 60, other, 40));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        String evidencePath = path(fixture.teamId()) + "/evidence";
        mockMvc.perform(get(evidencePath)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(evidencePath).with(as(fixture.manager()))).andExpect(status().isNotFound());
        JsonNode report = generate(fixture);
        mockMvc.perform(get(evidencePath).param("userId", owner.toString()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(owner.toString()));
        mockMvc.perform(get(evidencePath).with(as(owner))).andExpect(status().isNotFound());
        mockMvc.perform(get(evidencePath).param("userId", other.toString()).with(as(owner))).andExpect(status().isForbidden());
        mockMvc.perform(get(evidencePath).param("userId", "invalid").with(as(fixture.manager()))).andExpect(status().isBadRequest());
        mockMvc.perform(get(evidencePath).param("userId", UUID.randomUUID().toString()).with(as(fixture.manager())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("REPORT_MEMBER_NOT_FOUND"));
        UUID outsider = user("evidence-outsider");
        mockMvc.perform(get(evidencePath).with(as(outsider))).andExpect(status().isForbidden());
        mockMvc.perform(get(evidencePath).param("userId", owner.toString()).with(as(differentSpace.manager())))
                .andExpect(status().isForbidden());
        publish(fixture);
        JsonNode response = json(mockMvc.perform(get(evidencePath).with(as(owner))).andExpect(status().isOk()).andReturn());
        assertDecimal(response.get("workSummary").get("memberUnits"), "3.00");
        assertDecimal(response.get("workSummary").get("teamUnits"), "5.00");
        assertThat(response.get("details")).isEqualTo(member(report, owner).get("details"));
        assertThat(response.get("totalScore")).isEqualTo(member(report, owner).get("totalScore"));
        assertDecimal(response.get("workSummary").get("taskScore"), "100.0000");
        assertDecimal(response.get("workSummary").get("taskWeightedScore"), "70.0000");
        assertThat(response.toString()).doesNotContain(PRIVATE_REASON, "midCriteriaTotals", "finalCriteriaTotals", "evaluatorId");
        mockMvc.perform(get(evidencePath).param("userId", other.toString()).with(as(owner))).andExpect(status().isForbidden());
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?", fixture.teamId(), other);
        mockMvc.perform(get(evidencePath).with(as(other))).andExpect(status().isForbidden());
    }

    @Test @DisplayName("현재 작업과 산출물이 바뀌어도 확정 작업량과 배분은 유지하고 현재 설명과 자료 요약만 구분해 제공한다")
    void evidenceUsesSnapshotAndCurrentSummaries() throws Exception {
        Fixture fixture = fixture("evidence-snapshot", 2);
        ReadyTask completed = completeTask(fixture, 5, Map.of(fixture.leader(), 60, fixture.members().get(1), 40));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        JsonNode report = generate(fixture);
        String snapshot = jdbcTemplate.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId());
        jdbcTemplate.update("UPDATE tasks SET title='현재 작업명', weight=8, version=version+1 WHERE id=?", completed.taskId());
        jdbcTemplate.update("UPDATE task_assignments SET allocation_percent=50, contribution_description='현재 수행 설명으로 변경했습니다.' WHERE task_id=? AND user_id=?", completed.taskId(), fixture.leader());
        jdbcTemplate.update("UPDATE deliverables SET title='현재 산출물', version=version+1 WHERE task_id=?", completed.taskId());
        JsonNode response = json(mockMvc.perform(get(path(fixture.teamId()) + "/evidence").param("userId", fixture.leader().toString())
                .with(as(fixture.manager()))).andExpect(status().isOk()).andReturn());
        JsonNode task = response.get("tasks").get(0);
        assertThat(task.get("weightAtCutoff").asInt()).isEqualTo(5);
        assertThat(task.get("allocationAtCutoff").asInt()).isEqualTo(60);
        assertDecimal(task.get("assignedUnits"), "3.00");
        assertThat(task.get("current").get("title").asText()).isEqualTo("현재 작업명");
        assertThat(task.get("current").get("contributionDescription").asText()).isEqualTo("현재 수행 설명으로 변경했습니다.");
        assertThat(task.get("current").get("materials").get(0).get("title").asText()).isEqualTo("현재 산출물");
        assertThat(task.get("current").get("materials").get(0).has("text")).isFalse();
        assertThat(response.get("details")).isEqualTo(member(report, fixture.leader()).get("details"));
        assertThat(jdbcTemplate.queryForObject("SELECT snapshot_json::text FROM contribution_reports WHERE team_id=?", String.class, fixture.teamId())).isEqualTo(snapshot);
    }

    @Test @DisplayName("현재 작업이 없어도 계산에 반영된 작업과 확정값을 제거하지 않는다")
    void evidenceKeepsMissingCurrentTask() throws Exception {
        Fixture fixture = fixture("evidence-missing", 2);
        ReadyTask completed = completeTask(fixture, 3, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        generate(fixture);
        jdbcTemplate.update("UPDATE deliverables SET task_id=NULL WHERE task_id=?", completed.taskId());
        jdbcTemplate.update("DELETE FROM task_assignments WHERE task_id=?", completed.taskId());
        jdbcTemplate.update("DELETE FROM tasks WHERE id=?", completed.taskId());
        mockMvc.perform(get(path(fixture.teamId()) + "/evidence").param("userId", fixture.leader().toString()).with(as(fixture.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tasks[0].taskId").value(completed.taskId()))
                .andExpect(jsonPath("$.tasks[0].current.availability").value("MISSING"))
                .andExpect(jsonPath("$.tasks[0].current.title").isEmpty())
                .andExpect(jsonPath("$.tasks[0].current.contributionDescription").isEmpty())
                .andExpect(jsonPath("$.tasks[0].current.version").isEmpty())
                .andExpect(jsonPath("$.tasks[0].current.updatedAt").isEmpty())
                .andExpect(jsonPath("$.tasks[0].current.materials").isEmpty())
                .andExpect(jsonPath("$.workSummary.memberUnits").value(3));
    }

    @Test @DisplayName("반영된 완료 작업이 없는 팀원도 본인 평가 점수와 빈 작업 목록을 확인한다")
    void evidenceForMemberWithoutCompletedTasks() throws Exception {
        Fixture fixture = fixture("evidence-zero", 3);
        completeTask(fixture, 3, Map.of(fixture.leader(), 100));
        finishRounds(fixture, uniformScores(fixture, 3), uniformScores(fixture, 3));
        generate(fixture);
        publish(fixture);
        mockMvc.perform(get(path(fixture.teamId()) + "/evidence").with(as(fixture.members().get(2))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tasks").isEmpty())
                .andExpect(jsonPath("$.workSummary.memberUnits").value(0))
                .andExpect(jsonPath("$.workSummary.taskRatioPercent").value(0));
    }
}
