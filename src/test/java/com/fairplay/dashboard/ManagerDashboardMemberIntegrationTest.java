package com.fairplay.dashboard;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.dashboard.dto.ManagerDashboardMemberResponse;
import com.fairplay.dashboard.service.ManagerDashboardMemberQueryService;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceMembershipRemovalService;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamLeaveService;
import com.fairplay.team.service.TeamLifecycleGuard;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import com.fairplay.teamhome.dto.UpdateHomePreferencesRequest;
import com.fairplay.teamhome.service.HomePreferencesService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class ManagerDashboardMemberIntegrationTest extends PostgresIntegrationTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 26, 15, 0);

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary Clock testClock() {
            return Clock.fixed(Instant.parse("2026-10-26T06:00:00Z"), ZoneOffset.ofHours(9));
        }
    }

    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired TeamLeaveService teamLeaveService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired ManagerDashboardMemberQueryService managerDashboardMemberQueryService;
    @Autowired SpaceMembershipRemovalService spaceMembershipRemovalService;
    @Autowired TaskCommandService taskCommandService;
    @Autowired HomePreferencesService homePreferencesService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired TeamLifecycleGuard teamLifecycleGuard;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;

    UUID manager;
    UUID leader;
    UUID member;
    UUID applicant;
    UUID rejected;
    UUID outsider;
    long spaceId;
    long teamId;
    long otherSpaceId;

    @BeforeEach
    void setUp() {
        manager = user("관리자");
        outsider = user("다른 관리자");
        spaceId = spaceService.createSpace(manager, "관리 스페이스", null, NOW.minusDays(1), NOW.plusDays(30)).getId();
        spaceService.updateTeamBuildingPeriod(manager, spaceId, NOW.minusDays(1), NOW.plusDays(1), 0L);
        otherSpaceId = spaceService.createSpace(outsider, "다른 스페이스", null, NOW.minusDays(1), NOW.plusDays(30)).getId();
        leader = addParticipant("리더");
        member = addParticipant("같은 이름");
        applicant = addParticipant("같은 이름");
        rejected = addParticipant("같은 이름");
        teamId = teamService.createTeam(leader, spaceId, "관리 팀").id();
        addTeamMembership(teamId, member, TeamMembershipStatus.APPROVED);
        addTeamMembership(teamId, applicant, TeamMembershipStatus.PENDING);
        addTeamMembership(teamId, rejected, TeamMembershipStatus.REJECTED);
    }

    @Test @DisplayName("현재 참여자 전원을 관리자 우선·가입 시각·UUID로 정렬하고 승인 팀과 최소 필드만 반환한다")
    void listsEveryCurrentParticipantWithApprovedTeamOnly() throws Exception {
        // given
        UUID unassigned = addParticipant("미소속");
        jdbcTemplate.update("UPDATE space_memberships SET joined_at=? WHERE space_id=? AND user_id=?",
                NOW.minusHours(1), spaceId, unassigned);
        List<UUID> tiedUsers = new ArrayList<>(List.of(leader, member, applicant, rejected));
        tiedUsers.sort(Comparator.comparing(UUID::toString));
        List<UUID> expected = new ArrayList<>(List.of(manager, unassigned));
        expected.addAll(tiedUsers);
        var before = databaseState();

        // when
        JsonNode response = httpMembers();

        // then
        assertThat(response.isArray()).isTrue();
        assertThat(response).extracting(row -> UUID.fromString(row.get("userId").asText()))
                .containsExactlyElementsOf(expected);
        for (JsonNode row : response) {
            List<String> fields = new ArrayList<>();
            row.properties().forEach(field -> fields.add(field.getKey()));
            assertThat(fields).containsExactlyInAnyOrder("userId", "name", "role", "joinedAt", "team", "canRemove");
        }
        JsonNode managerRow = find(response, manager);
        assertThat(managerRow.get("role").asText()).isEqualTo("MANAGER");
        assertThat(managerRow.get("canRemove").asBoolean()).isFalse();
        assertThat(managerRow.get("joinedAt").asText()).isEqualTo("2026-10-26T15:00:00");
        assertThat(find(response, leader).get("team").get("role").asText()).isEqualTo("LEADER");
        assertThat(find(response, leader).get("canRemove").asBoolean()).isFalse();
        assertThat(find(response, member).get("team").get("teamId").asLong()).isEqualTo(teamId);
        assertThat(find(response, member).get("team").get("teamName").asText()).isEqualTo("관리 팀");
        assertThat(find(response, member).get("team").get("role").asText()).isEqualTo("MEMBER");
        for (UUID userId : List.of(applicant, rejected, unassigned)) {
            assertThat(find(response, userId).get("team").isNull()).isTrue();
            assertThat(find(response, userId).get("canRemove").asBoolean()).isTrue();
        }
        assertThat(databaseState()).isEqualTo(before);
    }

    @Test @DisplayName("참여자가 관리자 한 명뿐이어도 배열에 포함하며 전체 목록은 팀 필터를 적용하지 않는다")
    void returnsManagerAndIgnoresDashboardTeamSelection() throws Exception {
        mockMvc.perform(get("/api/spaces/{spaceId}/manager-dashboard/members", otherSpaceId).with(as(outsider)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].userId").value(outsider.toString()));
        mockMvc.perform(get(path()).param("teamId", Long.toString(teamId)).with(as(manager)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(5));
    }

    @Test @DisplayName("모든 상태의 담당 작업은 삭제 표시와 실제 제거를 함께 차단한다")
    void blocksAssignedWorkIncludingDone() throws Exception {
        for (String taskStatus : List.of("TODO", "IN_PROGRESS", "REVISING", "DONE")) {
            // given
            long taskId = createTask(member);
            jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ?='DONE' THEN ? ELSE NULL END WHERE id=?",
                    taskStatus, taskStatus, NOW, taskId);
            var before = databaseState();

            // when / then
            assertThat(find(httpMembers(), member).get("canRemove").asBoolean()).isFalse();
            assertDeleteError(member, "SPACE_MEMBER_HAS_DEPENDENCIES");
            assertThat(databaseState()).isEqualTo(before);
            jdbcTemplate.update("DELETE FROM tasks WHERE id=?", taskId);
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = TeamMembershipStatus.class, names = {"PENDING", "REJECTED"})
    @DisplayName("완료 작업을 남기고 같은 팀에 재신청한 참여자는 승인 전이면 제거할 수 없다")
    void reapplicationWithCompletedWorkBlocksRemoval(TeamMembershipStatus status) throws Exception {
        // given
        long taskId = createTask(member);
        var started = taskCommandService.updateTask(member, taskId,
                new UpdateTaskRequest(0L, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        var contribution = new UpdateTaskContributionRequest();
        contribution.setExpectedVersion(started.version());
        contribution.setContributionDescription("완료 작업에서 맡은 부분을 기록했습니다.");
        var saved = taskCommandService.updateContribution(member, taskId, contribution);
        storedDeliverable(taskId, member);
        taskCommandService.updateTask(member, taskId,
                new UpdateTaskRequest(saved.version(), null, null, null, null, null, TaskStatus.DONE, null, null));
        teamLeaveService.leaveTeam(member, teamId, null, null);
        assertThat(find(httpMembers(), member).get("canRemove").asBoolean()).isTrue();
        var application = teamApplicationService.apply(member, teamId);
        if (status == TeamMembershipStatus.REJECTED) {
            teamApplicationService.decideApplication(leader, application.getId(), status);
        }
        var before = databaseState();

        // when
        JsonNode participant = find(httpMembers(), member);

        // then
        assertThat(participant.get("team").isNull()).isTrue();
        assertThat(participant.get("canRemove").asBoolean()).isFalse();
        assertDeleteError(member, "SPACE_MEMBER_HAS_DEPENDENCIES");
        assertThat(databaseState()).isEqualTo(before);
    }

    @Test @DisplayName("미연결 산출물 등록자는 제거할 수 있고 산출물·등록자 계정·최초 작성자는 보존한다")
    void removesUnlinkedAuthorWithoutDeletingCommonDeliverables() throws Exception {
        // given
        storedDeliverable(null, member);
        var deliverablesBefore = jdbcTemplate.queryForList("SELECT * FROM deliverables ORDER BY id");
        var usersBefore = jdbcTemplate.queryForList("SELECT * FROM users ORDER BY id");
        long version = membershipVersion(teamId);

        // when
        assertThat(find(httpMembers(), member).get("canRemove").asBoolean()).isTrue();
        remove(member);

        // then
        assertThat(jdbcTemplate.queryForList("SELECT * FROM deliverables ORDER BY id")).isEqualTo(deliverablesBefore);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM users ORDER BY id")).isEqualTo(usersBefore);
        assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, member)).isFalse();
        assertThat(teamMembershipRepository.findBySpaceIdAndUserIdOrderByTeamIdAsc(spaceId, member)).isEmpty();
        assertThat(membershipVersion(teamId)).isEqualTo(version + 1);
        mockMvc.perform(get("/api/teams/{teamId}/deliverables", teamId).with(as(member)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/teams/{teamId}/deliverables", teamId).with(as(leader)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].authorId").value(member.toString()));
    }

    @Test @DisplayName("참여자 제거는 같은 스페이스 소속과 본인 설정만 정리하고 팀 업무·공유 일정·다른 소속·감사를 보존한다")
    void removesMembershipsAtomicallyAndPreservesTeamData() throws Exception {
        // given
        long secondTeam = teamService.createTeam(addParticipant("다른 리더"), spaceId, "다른 팀").id();
        long rejectedTeam = teamService.createTeam(addParticipant("거절 팀 리더"), spaceId, "거절 팀").id();
        addTeamMembership(secondTeam, member, TeamMembershipStatus.PENDING);
        addTeamMembership(rejectedTeam, member, TeamMembershipStatus.REJECTED);
        spaceMembershipRepository.save(new SpaceMembership(otherSpaceId, member, SpaceMemberRole.USER, NOW));
        homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(List.of("memo"), "민감한 개인 메모"));
        long task = createTask(leader);
        storedDeliverable(task, member);
        long calendarId = storedCalendar(member);
        var taskBefore = jdbcTemplate.queryForList("SELECT * FROM tasks ORDER BY id");
        var deliverablesBefore = jdbcTemplate.queryForList("SELECT * FROM deliverables ORDER BY id");
        var oldLogs = jdbcTemplate.queryForList("SELECT * FROM activity_logs ORDER BY id");
        long version = membershipVersion(teamId);
        long otherVersion = membershipVersion(secondTeam);
        long memberId = spaceMembershipRepository.findBySpaceIdAndUserId(spaceId, member).orElseThrow().getId();
        var request = teamDeletionService.createDeletionRequest(leader, teamId).response();

        // when
        remove(member);

        // then
        assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, member)).isFalse();
        assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(otherSpaceId, member)).isTrue();
        assertThat(teamMembershipRepository.findBySpaceIdAndUserIdOrderByTeamIdAsc(spaceId, member)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM home_preferences", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM calendar_events WHERE id=?", Integer.class, calendarId)).isOne();
        assertThat(jdbcTemplate.queryForList("SELECT * FROM tasks ORDER BY id")).isEqualTo(taskBefore);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM deliverables ORDER BY id")).isEqualTo(deliverablesBefore);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM teams WHERE space_id=?", Integer.class, spaceId)).isEqualTo(3);
        assertThat(membershipVersion(teamId)).isEqualTo(version + 1);
        assertThat(membershipVersion(secondTeam)).isEqualTo(otherVersion);
        assertThat(teamDeletionService.getDeletionRequest(leader, teamId).status().name()).isEqualTo("INVALIDATED");
        assertThat(teamDeletionService.getDeletionRequest(leader, teamId).id()).isEqualTo(request.id());
        assertThat(jdbcTemplate.queryForList("SELECT * FROM activity_logs ORDER BY id")).containsAll(oldLogs);
        var audit = jdbcTemplate.queryForMap("SELECT * FROM activity_logs WHERE action='SPACE_MEMBER_REMOVED'");
        assertThat(audit.get("actor_id")).isEqualTo(manager);
        assertThat(audit.get("target_type")).isEqualTo("SPACE_MEMBERSHIP");
        assertThat(audit.get("target_id")).isEqualTo(memberId);
        assertThat(audit.get("before_json").toString()).contains(member.toString(), "APPROVED", "PENDING", "REJECTED")
                .doesNotContain("민감한", "@", "같은 이름", "현재 원문");
        assertThat(audit.get("after_json").toString()).contains(member.toString());
        mockMvc.perform(get("/api/spaces/{spaceId}", spaceId).with(as(member))).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/teams/{teamId}", teamId).with(as(member))).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/spaces/{spaceId}", otherSpaceId).with(as(member))).andExpect(status().isOk());
        mockMvc.perform(get("/api/me").with(as(member))).andExpect(status().isOk());
        assertThat(errorCode(() -> createTask(leader))).isEqualTo("INSUFFICIENT_TEAM_MEMBERS");
    }

    @Test @DisplayName("대기·거절 신청만 제거할 때 승인 구성원 버전과 기존 팀 삭제 동의를 유지한다")
    void pendingRemovalDoesNotInvalidateApprovedDeletionConsent() throws Exception {
        // given
        var request = teamDeletionService.createDeletionRequest(leader, teamId).response();
        long version = membershipVersion(teamId);
        var consents = jdbcTemplate.queryForList("SELECT * FROM team_deletion_consents ORDER BY user_id");

        // when
        remove(applicant);
        remove(rejected);

        // then
        assertThat(membershipVersion(teamId)).isEqualTo(version);
        assertThat(teamDeletionService.getDeletionRequest(leader, teamId).status().name()).isEqualTo("PENDING");
        assertThat(teamDeletionService.getDeletionRequest(leader, teamId).id()).isEqualTo(request.id());
        assertThat(jdbcTemplate.queryForList("SELECT * FROM team_deletion_consents ORDER BY user_id")).isEqualTo(consents);
    }

    @Test @DisplayName("구성 잠금 전에는 팀빌딩 기간 미설정·시작 전·종료 후에도 미소속 참여자를 제거한다")
    void allowsCleanupOutsideTheTeamBuildingWindow() throws Exception {
        for (String period : List.of("unconfigured", "future", "closed")) {
            // given
            LocalDateTime opensAt = period.equals("unconfigured") ? null
                    : period.equals("future") ? NOW.plusDays(1) : NOW.minusDays(2);
            LocalDateTime closesAt = period.equals("unconfigured") ? null
                    : period.equals("future") ? NOW.plusDays(2) : NOW.minusDays(1);
            jdbcTemplate.update("UPDATE spaces SET team_building_opens_at=?,team_building_closes_at=? WHERE id=?",
                    opensAt, closesAt, spaceId);
            UUID participant = addParticipant("기간 밖 정리");

            // when / then
            assertThat(find(httpMembers(), participant).get("canRemove").asBoolean()).isTrue();
            remove(participant);
            assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, participant)).isFalse();
        }
    }

    @Test @DisplayName("관리자와 팀 리더는 제거하지 않으며 구성 잠금 후에는 미소속 참여자도 보호한다")
    void protectsManagerLeaderAndFrozenMemberships() throws Exception {
        // given
        createTask(leader);

        // when / then
        assertDeleteError(manager, "SPACE_MANAGER_REMOVAL_NOT_ALLOWED");
        assertDeleteError(leader, "TEAM_LEADER_REMOVAL_NOT_ALLOWED");
        jdbcTemplate.update("UPDATE spaces SET membership_locked_at=? WHERE id=?", NOW, spaceId);
        var before = databaseState();
        mockMvc.perform(delete(path(outsider)).with(as(manager)).with(csrf())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SPACE_MEMBER_NOT_FOUND"));
        assertDeleteError(manager, "SPACE_MANAGER_REMOVAL_NOT_ALLOWED");
        assertDeleteError(leader, "MEMBERSHIP_LOCKED");
        assertDeleteError(member, "MEMBERSHIP_LOCKED");
        assertDeleteError(applicant, "MEMBERSHIP_LOCKED");
        assertThat(httpMembers()).allSatisfy(row -> assertThat(row.get("canRemove").asBoolean()).isFalse());
        assertThat(databaseState()).isEqualTo(before);
    }

    @Test @DisplayName("명단과 삭제는 관리자 권한·세션·CSRF·경로 형식을 검사하고 권한 전에 대상 정보를 노출하지 않는다")
    void enforcesAuthenticationAuthorizationAndInputErrors() throws Exception {
        mockMvc.perform(get(path())).andExpect(status().isUnauthorized());
        mockMvc.perform(delete(path(member)).with(csrf())).andExpect(status().isUnauthorized());
        mockMvc.perform(delete(path(member)).with(as(manager))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        mockMvc.perform(delete(path(member)).with(as(manager)).with(csrf().useInvalidToken()))
                .andExpect(status().isForbidden());
        for (UUID unauthorized : List.of(member, outsider)) {
            mockMvc.perform(get(path()).with(as(unauthorized))).andExpect(status().isForbidden());
            mockMvc.perform(delete(path(UUID.randomUUID())).with(as(unauthorized)).with(csrf()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        for (String invalidId : List.of("0", "-1", "bad", "9223372036854775808")) {
            mockMvc.perform(get("/api/spaces/" + invalidId + "/manager-dashboard/members").with(as(manager)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            mockMvc.perform(delete("/api/spaces/" + invalidId + "/manager-dashboard/members/" + member)
                            .with(as(manager)).with(csrf())).andExpect(status().isBadRequest());
        }
        mockMvc.perform(delete(path() + "/invalid-uuid").with(as(manager)).with(csrf()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(get("/api/spaces/{id}/manager-dashboard/members", Long.MAX_VALUE).with(as(manager)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
        mockMvc.perform(delete("/api/spaces/{id}/manager-dashboard/members/{userId}", Long.MAX_VALUE, member)
                        .with(as(manager)).with(csrf())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SPACE_NOT_FOUND"));
        mockMvc.perform(delete(path(outsider)).with(as(manager)).with(csrf())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SPACE_MEMBER_NOT_FOUND"));
    }

    @Test @DisplayName("제거는 영구 차단이 아니며 재참여하더라도 이전 신청·팀 소속·개인 설정은 복구되지 않는다")
    void repeatedRemovalIsNotFoundAndRejoiningDoesNotRestoreMemberships() throws Exception {
        // given
        var code = spaceService.createJoinCode(manager, spaceId, 60L);
        homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(null, "복구하지 않는 메모"));
        long previousMembershipId = spaceMembershipRepository.findBySpaceIdAndUserId(spaceId, member).orElseThrow().getId();
        remove(member);
        long audits = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class);

        // when / then
        mockMvc.perform(delete(path(member)).with(as(manager)).with(csrf())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SPACE_MEMBER_NOT_FOUND"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM activity_logs", Long.class)).isEqualTo(audits);
        spaceService.joinSpace(member, code.getCode());
        assertThat(spaceMembershipRepository.findBySpaceIdAndUserId(spaceId, member).orElseThrow().getId())
                .isNotEqualTo(previousMembershipId);
        assertThat(teamMembershipRepository.findBySpaceIdAndUserIdOrderByTeamIdAsc(spaceId, member)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM home_preferences", Long.class)).isZero();
        assertThat(find(httpMembers(), member).get("team").isNull()).isTrue();
    }

    @Test @DisplayName("필수 감사 기록 실패 시 멤버십·개인 설정·구성원 버전과 삭제 동의 유효성을 함께 롤백한다")
    void rollsBackAllMembershipChangesWhenAuditInsertFails() {
        // given
        homePreferencesService.update(member, teamId, new UpdateHomePreferencesRequest(null, "보존할 메모"));
        teamDeletionService.createDeletionRequest(leader, teamId);
        var before = databaseState();
        jdbcTemplate.execute("""
                CREATE FUNCTION reject_member_removal_audit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.action='SPACE_MEMBER_REMOVED' THEN RAISE EXCEPTION 'test audit failure'; END IF;
                    RETURN NEW;
                END $$
                """);
        jdbcTemplate.execute("CREATE TRIGGER reject_member_removal_audit BEFORE INSERT ON activity_logs "
                + "FOR EACH ROW EXECUTE FUNCTION reject_member_removal_audit()");
        try {
            // when / then
            assertThatThrownBy(() -> spaceMembershipRemovalService.removeMember(manager, spaceId, member)).isInstanceOf(RuntimeException.class);
            assertThat(databaseState()).isEqualTo(before);
            assertThat(teamDeletionService.getDeletionRequest(leader, teamId).status().name()).isEqualTo("PENDING");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER reject_member_removal_audit ON activity_logs");
            jdbcTemplate.execute("DROP FUNCTION reject_member_removal_audit()");
        }
    }

    @Test @DisplayName("동시 담당 배분이 먼저 커밋되면 참여자 제거는 최신 업무 의존성을 확인하여 거부한다")
    void rechecksDependenciesAfterConcurrentWorkCommits() throws Exception {
        CountDownLatch workSaved = new CountDownLatch(1);
        CountDownLatch commitWork = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var writing = executor.submit(() -> new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                teamLifecycleGuard.acquireSharedTeamLock(teamId);
                createTask(member);
                workSaved.countDown();
                await(commitWork);
            }));
            try {
                assertThat(workSaved.await(10, TimeUnit.SECONDS)).isTrue();
                var removing = executor.submit(() -> errorCode(() -> spaceMembershipRemovalService.removeMember(manager, spaceId, member)));
                commitWork.countDown();
                writing.get(15, TimeUnit.SECONDS);
                assertThat(removing.get(15, TimeUnit.SECONDS)).isEqualTo("SPACE_MEMBER_HAS_DEPENDENCIES");
                assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, member)).isTrue();
            } finally {
                commitWork.countDown();
            }
        }
    }

    @Test @DisplayName("참여자 제거가 먼저 커밋되면 동시 업무 배분은 제거된 팀원을 담당자로 지정하지 못한다")
    void workCannotAssignARemovedMember() throws Exception {
        addTeamMembership(teamId, addParticipant("남은 팀원"), TeamMembershipStatus.APPROVED);
        CountDownLatch removed = new CountDownLatch(1);
        CountDownLatch commitRemoval = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var removing = executor.submit(() -> new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                spaceMembershipRemovalService.removeMember(manager, spaceId, member);
                removed.countDown();
                await(commitRemoval);
            }));
            try {
                assertThat(removed.await(10, TimeUnit.SECONDS)).isTrue();
                var assigning = executor.submit(() -> errorCode(() -> createTask(member)));
                commitRemoval.countDown();
                removing.get(15, TimeUnit.SECONDS);
                assertThat(assigning.get(15, TimeUnit.SECONDS)).isEqualTo("INVALID_TASK_ASSIGNEES");
                assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM task_assignments WHERE user_id=?", Long.class, member))
                        .isZero();
            } finally {
                commitRemoval.countDown();
            }
        }
    }

    @Test @DisplayName("팀 요약과 삭제 가능 표시를 조회하는 동안 업무 배분이 바뀌어도 같은 시점 조합을 반환한다")
    void memberSummaryAndRemovalEligibilityShareAReadSnapshot() throws Exception {
        long taskId = createTask(leader);
        jdbcTemplate.update("UPDATE teams SET name='업무 없음' WHERE id=?", teamId);
        CountDownLatch writingStarted = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var writing = executor.submit(() -> {
                for (int iteration = 0; iteration < 60; iteration++) {
                    boolean hasWork = iteration % 2 == 0;
                    new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                        teamLifecycleGuard.acquireSharedTeamLock(teamId);
                        jdbcTemplate.update("UPDATE task_assignments SET user_id=? WHERE task_id=?", hasWork ? member : leader, taskId);
                        jdbcTemplate.update("UPDATE teams SET name=? WHERE id=?", hasWork ? "업무 있음" : "업무 없음", teamId);
                    });
                    writingStarted.countDown();
                }
            });
            assertThat(writingStarted.await(10, TimeUnit.SECONDS)).isTrue();
            for (int iteration = 0; iteration < 60; iteration++) {
                ManagerDashboardMemberResponse response = managerDashboardMemberQueryService.getMembers(manager, spaceId).stream()
                        .filter(participant -> participant.userId().equals(member)).findFirst().orElseThrow();
                assertThat(response.canRemove()).isEqualTo(response.team().teamName().equals("업무 없음"));
            }
            writing.get(20, TimeUnit.SECONDS);
        }
    }

    @Test @DisplayName("참여자 제거가 먼저 커밋되면 동시에 진행된 가입 승인은 신청을 복구하지 않는다")
    void approvalCannotRestoreAnApplicationRemovedWithTheSpaceMembership() throws Exception {
        long applicationId = teamMembershipRepository.findByTeamIdAndUserId(teamId, applicant).orElseThrow().getId();
        CountDownLatch removed = new CountDownLatch(1);
        CountDownLatch commitRemoval = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var removing = executor.submit(() -> new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                spaceMembershipRemovalService.removeMember(manager, spaceId, applicant);
                removed.countDown();
                await(commitRemoval);
            }));
            try {
                assertThat(removed.await(10, TimeUnit.SECONDS)).isTrue();
                var approving = executor.submit(() -> errorCode(() ->
                        teamApplicationService.decideApplication(leader, applicationId, TeamMembershipStatus.APPROVED)));
                commitRemoval.countDown();
                removing.get(15, TimeUnit.SECONDS);
                assertThat(approving.get(15, TimeUnit.SECONDS)).isEqualTo("APPLICATION_NOT_FOUND");
                assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, applicant)).isFalse();
                assertThat(teamMembershipRepository.findById(applicationId)).isEmpty();
            } finally {
                commitRemoval.countDown();
            }
        }
    }

    @Test @DisplayName("최초 MID 개방이 먼저 커밋되면 참여자 제거를 차단하고 고정 평가 집합을 보존한다")
    void midOpeningFreezesMembershipBeforeConcurrentRemoval() throws Exception {
        jdbcTemplate.update("UPDATE spaces SET team_building_closes_at=? WHERE id=?", NOW.minusHours(1), spaceId);
        long roundId = evaluationRoundService.create(manager, spaceId, new CreateEvaluationRoundRequest(
                EvaluationRoundType.MID, NOW.minusMinutes(30), NOW.plusDays(1))).id();
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch commitOpening = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var opening = executor.submit(() -> new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
                processSchedulesAndGetRound(manager, roundId);
                opened.countDown();
                await(commitOpening);
            }));
            try {
                assertThat(opened.await(10, TimeUnit.SECONDS)).isTrue();
                var removing = executor.submit(() -> errorCode(() -> spaceMembershipRemovalService.removeMember(manager, spaceId, member)));
                commitOpening.countDown();
                opening.get(15, TimeUnit.SECONDS);
                assertThat(removing.get(15, TimeUnit.SECONDS)).isEqualTo("MEMBERSHIP_LOCKED");
                assertThat(jdbcTemplate.queryForList("SELECT user_id FROM evaluation_round_participants WHERE round_id=?",
                        UUID.class, roundId)).containsExactlyInAnyOrder(leader, member);
                assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, member)).isTrue();
            } finally {
                commitOpening.countDown();
            }
        }
    }

    private UUID user(String name) {
        String subject = "space-participant-" + UUID.randomUUID();
        return authService.login(new GoogleIdentity(subject, subject + "@example.invalid", name)).id();
    }

    private UUID addParticipant(String name) {
        UUID userId = user(name);
        spaceMembershipRepository.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER, NOW));
        return userId;
    }

    private void addTeamMembership(long targetTeamId, UUID userId, TeamMembershipStatus membershipStatus) {
        teamMembershipRepository.save(new TeamMembership(targetTeamId, spaceId, userId, membershipStatus, NOW));
    }

    private long createTask(UUID assignee) {
        return taskCommandService.createTask(leader, teamId, new CreateTaskRequest("담당 작업", "수행 설명", 30,
                NOW.minusDays(1), NOW.plusDays(1), List.of(new TaskAssigneeRequest(assignee, 100)))).id();
    }

    private void storedDeliverable(Long taskId, UUID authorId) {
        jdbcTemplate.update("INSERT INTO deliverables(team_id,task_id,author_id,title,type,text,version,created_at,updated_at) "
                        + "VALUES(?,?,?,?,'TEXT',?,0,?,?)", teamId, taskId, authorId, "현재 자료", "현재 원문", NOW, NOW);
    }

    private long storedCalendar(UUID authorId) {
        return jdbcTemplate.queryForObject("INSERT INTO calendar_events(team_id,author_id,title,kind,notes,all_day,start_at,end_at,"
                        + "schedule,version,created_at,updated_at) VALUES(?,?,?,'meeting','',false,?,?,?::jsonb,0,?,?) RETURNING id",
                Long.class, teamId, authorId, "보존할 공유 일정", NOW, NOW.plusHours(1), "{\"mode\":\"single\"}", NOW, NOW);
    }

    private long membershipVersion(long targetTeamId) {
        return jdbcTemplate.queryForObject("SELECT membership_version FROM teams WHERE id=?", Long.class, targetTeamId);
    }

    private List<List<Map<String, Object>>> databaseState() {
        return List.of("users", "spaces", "space_memberships", "teams", "team_memberships", "tasks", "task_assignments",
                        "deliverables", "calendar_events", "home_preferences", "team_deletion_requests", "team_deletion_consents",
                        "evaluation_rounds", "evaluation_round_participants", "activity_logs").stream()
                .map(table -> jdbcTemplate.queryForList("SELECT * FROM " + table + " ORDER BY 1,2")).toList();
    }

    private JsonNode httpMembers() throws Exception {
        return jsonMapper.readTree(mockMvc.perform(get(path()).with(as(manager))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode find(JsonNode rows, UUID userId) {
        for (JsonNode row : rows) if (row.get("userId").asText().equals(userId.toString())) return row;
        throw new AssertionError("참여자 응답 없음: " + userId);
    }

    private void remove(UUID userId) throws Exception {
        mockMvc.perform(delete(path(userId)).with(as(manager)).with(csrf()))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
    }

    private void assertDeleteError(UUID userId, String code) throws Exception {
        mockMvc.perform(delete(path(userId)).with(as(manager)).with(csrf())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(code));
    }

    private String path() { return "/api/spaces/" + spaceId + "/manager-dashboard/members"; }
    private String path(UUID userId) { return path() + "/" + userId; }

    private RequestPostProcessor as(UUID userId) {
        return authentication(new UsernamePasswordAuthenticationToken(userId.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private String errorCode(Runnable operation) {
        try {
            operation.run();
            return "SUCCESS";
        } catch (ApiException exception) {
            return exception.getCode();
        }
    }

    private void await(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) throw new AssertionError("동시성 검증 대기 시간 초과");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }
}
