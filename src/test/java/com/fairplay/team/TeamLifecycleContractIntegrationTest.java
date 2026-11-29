package com.fairplay.team;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableSearchRequest;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.deliverable.service.DeliverableQueryService;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.team.dto.response.TeamDeletionRequestResponse;
import com.fairplay.team.entity.TeamDeletionConsentDecision;
import com.fairplay.team.entity.TeamDeletionRequestStatus;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamLeaveService;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class TeamLifecycleContractIntegrationTest extends PostgresIntegrationTest {
    private static final DeliverableSearchRequest DEFAULT_SEARCH =
            new DeliverableSearchRequest(null, null, null, null, null);
    private static final Path ROOT = tempRoot();
    @DynamicPropertySource static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.deliverables.storage-root", ROOT::toString);
    }
    @Autowired MockMvc mockMvc;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired TeamLeaveService teamLeaveService;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired DeliverableQueryService deliverableQueryService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired FileCleanupService fileCleanupService;
    @Autowired LocalFileStore localFileStore;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @Autowired JsonMapper jsonMapper;

    @Test
    void unansweredVotesFreezeWorkAndWithdrawalCancelsWithoutReusingVotes() throws Exception {
        Fixture f = fixture();
        var created = teamDeletionService.createDeletionRequest(f.leader, f.team);
        assertThat(created.created()).isTrue();
        var request = created.response();
        assertThat(request.members()).allSatisfy(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
        assertThat(request.workFrozen()).isTrue();
        assertThat(request.members()).hasSize(2).allSatisfy(member -> {
            assertThat(member.consentedAt()).isNull();
            assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED);
        });
        mockMvc.perform(post("/api/teams/{id}/deletion-requests", f.team).with(as(f.leader)).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(request.id()));
        var consented = teamDeletionService.updateDeletionConsent(f.member, request.id(), true);
        var repeated = teamDeletionService.updateDeletionConsent(f.member, request.id(), true);
        assertThat(repeated).isEqualTo(consented);
        teamDeletionService.updateDeletionConsent(f.leader, request.id(), true);
        assertThat(teamDeletionService.getDeletionRequest(f.member, f.team).canDelete()).isFalse();
        assertCode(() -> teamDeletionService.deleteTeam(f.leader, f.team, request.id(), 0L), "VERSION_CONFLICT");
        var withdrawn = teamDeletionService.updateDeletionConsent(f.member, request.id(), false);
        assertThat(withdrawn.status()).isEqualTo(TeamDeletionRequestStatus.CANCELLED);
        assertThat(withdrawn.workFrozen()).isFalse();
        assertThat(withdrawn.members()).filteredOn(member -> member.userId().equals(f.member))
                .singleElement().satisfies(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.REJECTED));
        assertThat(withdrawn.members().stream().filter(m -> m.userId().equals(f.member)).findFirst().orElseThrow().consentedAt()).isNull();
        assertThat(teamDeletionService.updateDeletionConsent(f.member, request.id(), false)).isEqualTo(withdrawn);
        assertCode(() -> teamDeletionService.deleteTeam(f.leader, f.team, request.id(), withdrawn.version()), "TEAM_DELETION_REQUEST_CANCELLED");
        assertCode(() -> teamDeletionService.updateDeletionConsent(f.member, request.id(), true), "TEAM_DELETION_REQUEST_CANCELLED");
        var replacement = teamDeletionService.createDeletionRequest(f.leader, f.team);
        assertThat(replacement.created()).isTrue();
        assertThat(replacement.response().id()).isNotEqualTo(request.id());
        assertThat(replacement.response().members()).allSatisfy(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
        assertThat(replacement.response().workFrozen()).isTrue();
        assertThat(replacement.response().members()).allSatisfy(m -> assertThat(m.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
    }

    @Test
    void sessionCsrfRolesAndInputValidationApplyToAllNewEndpoints() throws Exception {
        Fixture f = fixture();
        UUID manager = user();
        spaceMembershipRepository.save(new SpaceMembership(f.space, manager, SpaceMemberRole.MANAGER));
        UUID pending = user();
        spaceMembershipRepository.save(new SpaceMembership(f.space, pending, SpaceMemberRole.USER));
        teamApplicationService.apply(pending, f.team);
        var request = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        for (UUID denied : List.of(manager, pending)) {
            mockMvc.perform(get("/api/teams/{id}/deletion-request", f.team).with(as(denied)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(put("/api/team-deletion-requests/{id}/consent", request.id()).with(as(denied)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"agree\":true}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/teams/{id}/members/me", f.team).with(as(denied)).with(csrf()))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(post("/api/teams/{id}/deletion-requests", f.team).with(as(f.member)).with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/teams/{id}/deletion-request", f.team)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/teams/{id}/deletion-requests", f.team).with(as(f.leader)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        for (String body : List.of("{}", "{\"agree\":null}", "{\"agree\":{}}")) {
            mockMvc.perform(put("/api/team-deletion-requests/{id}/consent", request.id()).with(as(f.member)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mockMvc.perform(delete("/api/teams/{id}", f.team).with(as(f.leader)).with(csrf()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(delete("/api/teams/{id}", f.team).with(as(f.leader)).with(csrf())
                        .param("deletionRequestId", request.id().toString()).param("expectedVersion", "-1"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/teams/{id}/deletion-request", 99999999L).with(as(f.leader)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mockMvc.perform(get("/api/teams/{id}/deletion-request", -1).with(as(f.leader))).andExpect(status().isBadRequest());
    }

    @Test
    void membershipLeaveAndRejoinInvalidatePreviousDeletionConsent() {
        Fixture f = fixture();
        var request = ready(f);
        teamLeaveService.leaveTeam(f.member, f.team, null, null);
        assertThat(teamDeletionService.getDeletionRequest(f.leader, f.team).status()).isEqualTo(TeamDeletionRequestStatus.INVALIDATED);
        approveMember(f, f.member);
        assertThat(teamDeletionService.getDeletionRequest(f.leader, f.team).status()).isEqualTo(TeamDeletionRequestStatus.INVALIDATED);
        assertCode(() -> teamDeletionService.updateDeletionConsent(f.member, request.id(), true), "TEAM_DELETION_REQUEST_INVALIDATED");
        var replacement = teamDeletionService.createDeletionRequest(f.leader, f.team);
        assertThat(replacement.created()).isTrue();
        assertThat(replacement.response().members()).allSatisfy(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
        assertThat(replacement.response().id()).isNotEqualTo(request.id());
        assertCode(() -> teamDeletionService.deleteTeam(f.leader, f.team, request.id(), request.version()), "TEAM_DELETION_REQUEST_INVALIDATED");
    }

    @Test
    void membershipFreezeBlocksChangesButAllowsProgressReads() {
        Fixture f = fixture();
        var request = ready(f);
        jdbcTemplate.update("UPDATE spaces SET membership_locked_at=? WHERE id=?", LocalDateTime.now(ZoneOffset.ofHours(9)), f.space);
        assertThat(teamDeletionService.getDeletionRequest(f.leader, f.team).canDelete()).isFalse();
        assertCode(() -> teamDeletionService.createDeletionRequest(f.leader, f.team), "MEMBERSHIP_LOCKED");
        assertCode(() -> teamDeletionService.updateDeletionConsent(f.member, request.id(), true), "MEMBERSHIP_LOCKED");
        assertCode(() -> teamDeletionService.deleteTeam(f.leader, f.team, request.id(), request.version()), "MEMBERSHIP_LOCKED");
        assertCode(() -> teamLeaveService.leaveTeam(f.member, f.team, null, null), "MEMBERSHIP_LOCKED");
        // Rejection only cancels the request; it must remain possible to release a work freeze after MID.
        assertThat(teamDeletionService.updateDeletionConsent(f.member, request.id(), false).status()).isEqualTo(TeamDeletionRequestStatus.CANCELLED);
        assertThat(teamDeletionService.getDeletionRequest(f.leader, f.team).workFrozen()).isFalse();
    }

    @Test
    void aSingleMemberMustUseExplicitConsentAndTeamDeletion() {
        Fixture f = fixture();
        teamLeaveService.leaveTeam(f.member, f.team, null, null);
        assertCode(() -> teamLeaveService.leaveTeam(f.leader, f.team, null, null), "LAST_MEMBER_MUST_DELETE_TEAM");
        var request = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        assertThat(request.members()).hasSize(1);
        assertCode(() -> teamDeletionService.deleteTeam(f.leader, f.team, request.id(), request.version()), "TEAM_DELETION_CONSENT_INCOMPLETE");
        var consented = teamDeletionService.updateDeletionConsent(f.leader, request.id(), true);
        teamDeletionService.deleteTeam(f.leader, f.team, request.id(), consented.version());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM users", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM space_memberships", Integer.class)).isEqualTo(2);
    }

    @Test
    @DisplayName("팀 생성 기간 종료 후 스페이스의 마지막 팀을 삭제할 수 없다")
    void lastTeamCannotBeDeletedOutsideBuildingPeriod() {
        Fixture f = fixture();
        var request = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        teamDeletionService.updateDeletionConsent(f.leader, request.id(), true);
        var consented = teamDeletionService.updateDeletionConsent(f.member, request.id(), true);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.ofHours(9));
        jdbcTemplate.update("UPDATE spaces SET team_building_opens_at=?, team_building_closes_at=? WHERE id=?",
                now.minusDays(2), now.minusDays(1), f.space);

        assertCode(() -> teamDeletionService.createDeletionRequest(f.leader, f.team), "LAST_TEAM_DELETION_NOT_ALLOWED");
        assertCode(() -> teamDeletionService.deleteTeam(f.leader, f.team, request.id(), consented.version()),
                "LAST_TEAM_DELETION_NOT_ALLOWED");
    }

    @Test
    @DisplayName("팀 탈퇴 화면에서 미완료 작업을 일괄 인계하고 산출물을 보존한다")
    void handsOffOpenWorkWhenLeaving() throws Exception {
        Fixture f = fixture();
        long taskId = createTask(f);
        var material = deliverableCommandService.createTextDeliverable(f.member, f.team,
                new CreateDeliverableRequest(taskId, "작업 자료", null, "보존할 본문"));
        String path = "/api/teams/" + f.team + "/members/me";

        mockMvc.perform(get(path + "/leave-preview").with(as(f.member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requiresNextLeader").value(false))
                .andExpect(jsonPath("$.eligibleMembers[0].userId").value(f.leader.toString()))
                .andExpect(jsonPath("$.eligibleMembers[0].openTaskCount").value(0))
                .andExpect(jsonPath("$.handoffTasks[0].id").value(taskId))
                .andExpect(result -> {
                    var payload = jsonMapper.readTree(result.getResponse().getContentAsByteArray());
                    assertThat(LocalDateTime.parse(payload.path("handoffTasks").get(0).path("dueAt").asText()))
                            .isEqualTo(taskQueryService.getTask(f.member, taskId).task().dueAt());
                })
                .andExpect(jsonPath("$.handoffTasks[0].allocationPercent").value(100));
        mockMvc.perform(delete(path).param("handoffToUserId", f.member.toString()).with(as(f.member)).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_HANDOFF_RECIPIENT"));
        assertThat(taskQueryService.getTask(f.member, taskId).task().assignees()).singleElement()
                .satisfies(assignment -> assertThat(assignment.userId()).isEqualTo(f.member));

        mockMvc.perform(delete(path).param("handoffToUserId", f.leader.toString()).with(as(f.member)).with(csrf()))
                .andExpect(status().isNoContent());
        var task = taskQueryService.getTask(f.leader, taskId);
        assertThat(task.task().assignees()).singleElement().satisfies(assignment -> {
            assertThat(assignment.userId()).isEqualTo(f.leader);
            assertThat(assignment.allocationPercent()).isEqualTo(100);
        });
        assertThat(task.deliverableSummary()).singleElement()
                .satisfies(summary -> assertThat(summary.id()).isEqualTo(material.id()));
        assertThat(teamService.getTeamDetail(f.leader, f.team).approvedMemberCount()).isEqualTo(1);
        mockMvc.perform(get(path + "/leave-preview").with(as(f.member))).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("탈퇴 시 완료 작업은 보존하고 미완료 배분은 인계하며 오래된 계획은 전부 거부한다")
    void distributesHandoffsAndRejectsStalePlan() throws Exception {
        // given
        Fixture f = fixture();
        UUID colleague = user();
        spaceMembershipRepository.save(new SpaceMembership(f.space, colleague, SpaceMemberRole.USER));
        approveMember(f, colleague);
        long first = createTask(f);
        long second = createTask(f);
        long firstCompleted = createTask(f);
        long secondCompleted = createTask(f);
        jdbcTemplate.update("UPDATE tasks SET status='DONE', completed_at=now() WHERE id IN (?,?)",
                firstCompleted, secondCompleted);
        var firstTask = taskCommandService.updateTask(f.member, first, new UpdateTaskRequest(0L, null, null,
                null, null, null, null, List.of(new TaskAssigneeRequest(f.member, 60),
                        new TaskAssigneeRequest(f.leader, 40)), null));
        var secondTask = taskQueryService.getTask(f.member, second).task();
        jdbcTemplate.update("""
                UPDATE task_assignments SET contribution_description=?, contribution_updated_at=?
                WHERE task_id IN (?,?)
                """, "완료 작업에 기여한 수행 설명", LocalDateTime.now(ZoneOffset.ofHours(9)), firstCompleted, secondCompleted);
        var completedAssignmentsBefore = jdbcTemplate.queryForList("""
                SELECT id, task_id, user_id, allocation_percent, contribution_description, contribution_updated_at
                FROM task_assignments WHERE task_id IN (?,?) ORDER BY id
                """, firstCompleted, secondCompleted);
        var stateBeforeStalePlan = teamLeaveState();
        String path = "/api/teams/" + f.team + "/members/me/leave";

        var firstHandoff = Map.of("taskId", first, "recipientId", f.leader, "expectedVersion", firstTask.version());
        var staleHandoff = Map.of("taskId", second, "recipientId", colleague, "expectedVersion", secondTask.version() + 1);
        // when / then
        mockMvc.perform(post(path).with(as(f.member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("handoffs", List.of(firstHandoff, staleHandoff)))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_LEAVE_HANDOFF_CHANGED"));
        assertThat(teamLeaveState()).isEqualTo(stateBeforeStalePlan);

        var secondHandoff = Map.of("taskId", second, "recipientId", colleague, "expectedVersion", secondTask.version());
        mockMvc.perform(post(path).with(as(f.member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("handoffs", List.of(firstHandoff, secondHandoff)))))
                .andExpect(status().isNoContent());
        assertThat(taskQueryService.getTask(f.leader, first).task().assignees()).singleElement()
                .satisfies(assignment -> {
                    assertThat(assignment.userId()).isEqualTo(f.leader);
                    assertThat(assignment.allocationPercent()).isEqualTo(100);
                });
        assertThat(taskQueryService.getTask(colleague, second).task().assignees()).singleElement()
                .satisfies(assignment -> assertThat(assignment.userId()).isEqualTo(colleague));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM task_assignments
                WHERE task_id IN (?,?) AND user_id=? AND allocation_percent=100 AND left_team_at IS NOT NULL
                """, Integer.class, firstCompleted, secondCompleted, f.member)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForList("""
                SELECT id, task_id, user_id, allocation_percent, contribution_description, contribution_updated_at
                FROM task_assignments WHERE task_id IN (?,?) ORDER BY id
                """, firstCompleted, secondCompleted)).isEqualTo(completedAssignmentsBefore);
        assertThat(taskQueryService.getTask(f.leader, first).task().version()).isEqualTo(firstTask.version() + 1);
        assertThat(taskQueryService.getTask(colleague, second).task().version()).isEqualTo(secondTask.version() + 1);
        var audit = jsonMapper.readTree(jdbcTemplate.queryForObject("""
                SELECT before_json::text FROM activity_logs WHERE action='TEAM_LEFT' AND target_id=?
                """, String.class, f.team));
        assertThat(audit.path("assignments").size()).isEqualTo(4);
        for (var assignment : audit.path("assignments")) {
            if (assignment.path("taskId").asLong() == first) {
                assertThat(assignment.path("allocationPercent").asInt()).isEqualTo(60);
                assertThat(assignment.path("handedOffToUserId").asString()).isEqualTo(f.leader.toString());
            } else if (assignment.path("status").asString().equals("DONE")) {
                assertThat(assignment.path("contributionDescription").asString()).isEqualTo("완료 작업에 기여한 수행 설명");
                assertThat(assignment.path("handedOffToUserId").isNull()).isTrue();
            }
        }
        assertThat(teamService.getTeamDetail(f.leader, f.team).approvedMemberCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("작업 인계와 리더 승계 후 실패하면 완료 배정·이력·알림·멤버십을 모두 롤백한다")
    void rollsBackTaskHandoffsAndMembershipWhenLeaveTransactionFails() {
        // given
        Fixture f = fixture();
        long openTaskId = createTask(f);
        long completedTaskId = createTask(f);
        for (long taskId : List.of(openTaskId, completedTaskId)) {
            taskCommandService.updateTask(f.member, taskId, new UpdateTaskRequest(0L, null, null,
                    null, null, null, null, List.of(new TaskAssigneeRequest(f.leader, 60),
                            new TaskAssigneeRequest(f.member, 40)), null));
        }
        jdbcTemplate.update("UPDATE tasks SET status='DONE', completed_at=now() WHERE id=?", completedTaskId);
        var stateBeforeLeave = teamLeaveState();

        // when
        assertThatThrownBy(() -> new TransactionTemplate(platformTransactionManager).executeWithoutResult(status -> {
            teamLeaveService.leaveTeam(f.leader, f.team, f.member, f.member);
            assertThat(jdbcTemplate.queryForObject("SELECT leader_id FROM teams WHERE id=?", UUID.class, f.team))
                    .isEqualTo(f.member);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM team_memberships WHERE team_id=? AND user_id=?
                    """, Integer.class, f.team, f.leader)).isZero();
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT allocation_percent FROM task_assignments WHERE task_id=? AND user_id=?
                    """, Integer.class, openTaskId, f.member)).isEqualTo(100);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT left_team_at FROM task_assignments WHERE task_id=? AND user_id=?
                    """, LocalDateTime.class, completedTaskId, f.leader)).isNotNull();
            for (String table : List.of("task_work_history", "personal_notification_outbox", "team_briefing_events", "activity_logs")) {
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM " + table, Integer.class))
                        .isGreaterThan(stateBeforeLeave.get(table).size());
            }
            throw new IllegalStateException("탈퇴 트랜잭션 실패");
        })).isInstanceOf(IllegalStateException.class).hasMessage("탈퇴 트랜잭션 실패");

        // then
        assertThat(teamLeaveState()).isEqualTo(stateBeforeLeave);
    }

    private Map<String, List<Map<String, Object>>> teamLeaveState() {
        Map<String, List<Map<String, Object>>> stateByTable = new HashMap<>();
        for (String table : List.of("teams", "team_memberships", "tasks", "task_assignments", "task_work_history",
                "personal_notification_outbox", "team_briefing_events", "activity_logs")) {
            stateByTable.put(table, jdbcTemplate.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        return stateByTable;
    }

    @Test
    void leaderSuccessionAndRegularMemberInputKeepRolesConsistent() {
        Fixture f = fixture();
        var common = deliverableCommandService.createTextDeliverable(f.leader, f.team, new CreateDeliverableRequest(null, "리더의 공용 자료", null, "보존할 본문"));

        assertCode(() -> teamLeaveService.leaveTeam(f.member, f.team, f.leader, null), "INVALID_REQUEST");
        assertCode(() -> teamLeaveService.leaveTeam(f.leader, f.team, f.leader, null), "INVALID_NEXT_LEADER");
        assertCode(() -> teamLeaveService.leaveTeam(f.leader, f.team, UUID.randomUUID(), null), "INVALID_NEXT_LEADER");
        teamLeaveService.leaveTeam(f.leader, f.team, f.member, null);
        assertThat(jdbcTemplate.queryForObject("SELECT leader_id FROM teams WHERE id=?", UUID.class, f.team)).isEqualTo(f.member);
        assertThat(deliverableQueryService.getDeliverables(f.member, f.team, null, 0, 20, DEFAULT_SEARCH)).singleElement().satisfies(remaining -> {
            assertThat(remaining.id()).isEqualTo(common.id());
            assertThat(remaining.authorId()).isEqualTo(f.leader);
            assertThat(remaining.text()).isEqualTo("보존할 본문");
        });
    }

    @Test
    void oneMemberBlocksTaskWritesButStillAllowsReadingAndCleanup() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        jdbcTemplate.update("UPDATE tasks SET status='IN_PROGRESS' WHERE id=?", task);
        teamLeaveService.leaveTeam(f.leader, f.team, f.member, null);
        for (String change : List.of("\"title\":\"수정\"", "\"status\":\"TODO\"")) {
            mockMvc.perform(patch("/api/tasks/{id}", task).with(as(f.member)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,"+change+"}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        }
        mockMvc.perform(patch("/api/tasks/{id}", task).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"status\":\"DONE\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        mockMvc.perform(patch("/api/tasks/{id}/contribution", task).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"contributionDescription\":\"최소 인원 검증 설명\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        assertCode(() -> createTask(f), "INSUFFICIENT_TEAM_MEMBERS");
        mockMvc.perform(patch("/api/tasks/{id}", task).with(as(f.leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"수정\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/tasks/{id}", task).with(as(f.member))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"수정\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/tasks/{id}", task).with(as(f.member))).andExpect(status().isOk());
        assertThat(taskQueryService.getTask(f.member, task).task().version()).isZero();
        mockMvc.perform(delete("/api/tasks/{id}", task).param("expectedVersion", "0").with(as(f.member)).with(csrf()))
                .andExpect(status().isNoContent());
    }

    @Test
    void oneMemberBlocksLinkedTextAndFileWritesButNotSharedMaterialsOrCleanup() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        var linkedText = deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(task, "원본 텍스트", null, "원본"));
        var linkedFile = deliverableCommandService.createFileDeliverable(f.member, f.team, new UploadDeliverableRequest(task, "원본 파일", null), new MockMultipartFile("file", "old.txt", "text/plain", "원본 파일".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String originalKey = jdbcTemplate.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, linkedFile.id());
        teamLeaveService.leaveTeam(f.leader, f.team, f.member, null);
        mockMvc.perform(post("/api/teams/{teamId}/deliverables", f.team).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"taskId\":"+task+",\"title\":\"자료\",\"text\":\"내용\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        mockMvc.perform(multipart("/api/teams/{teamId}/deliverables/files", f.team)
                        .file(new MockMultipartFile("file", "new.txt", "text/plain", "새 파일".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .file(new MockMultipartFile("metadata", "", "application/json", jsonMapper.writeValueAsBytes(new UploadDeliverableRequest(task, "새 파일", null))))
                        .with(as(f.member)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        for (long id : List.of(linkedText.id(), linkedFile.id())) {
            mockMvc.perform(patch("/api/deliverables/{id}", id).with(as(f.member)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"수정\"}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        }
        mockMvc.perform(multipart(org.springframework.http.HttpMethod.PATCH, "/api/deliverables/{id}", linkedFile.id())
                        .file(new MockMultipartFile("metadata", "", "application/json", "{\"expectedVersion\":0}".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .file(new MockMultipartFile("file", "replacement.txt", "text/plain", "교체 파일".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .with(as(f.member)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        assertThat(taskQueryService.getTask(f.member, task).task().version()).isEqualTo(2L);
        assertThat(jdbcTemplate.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, linkedFile.id())).isEqualTo(originalKey);
        assertThat(localFileStore.exists(originalKey)).isTrue();
        mockMvc.perform(get("/api/teams/{teamId}/deliverables", f.team).with(as(f.member))).andExpect(status().isOk());
        mockMvc.perform(get("/api/deliverables/{id}/file", linkedFile.id()).with(as(f.member))).andExpect(status().isOk());
        var shared = deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(null, "공용 자료", null, "내용"));
        mockMvc.perform(patch("/api/deliverables/{id}", shared.id()).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"공용 수정\"}"))
                .andExpect(status().isOk());
        for (long id : List.of(linkedText.id(), linkedFile.id())) {
            mockMvc.perform(delete("/api/deliverables/{id}", id).param("expectedVersion", "0").with(as(f.member)).with(csrf()))
                    .andExpect(status().isNoContent());
        }
        taskCommandService.deleteTask(f.member, task, 4L);
    }

    @Test
    void workWritesResumeWhenAnotherMemberIsApproved() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        teamLeaveService.leaveTeam(f.leader, f.team, f.member, null);
        assertCode(() -> taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(0L, "다시 작성", null, null, null, null, null, null, null)), "INSUFFICIENT_TEAM_MEMBERS");
        long application = teamApplicationService.apply(f.leader, f.team).getId();
        teamApplicationService.decideApplication(f.member, application, TeamMembershipStatus.APPROVED);
        taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(0L, "다시 작성", null, null, null, null, null, null, null));
        taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(1L, "다시 수정", null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        var created = deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(task, "다시 등록", null, "내용"));
        mockMvc.perform(patch("/api/deliverables/{id}", created.id()).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"다시 수정\"}"))
                .andExpect(status().isOk());
        assertThat(taskQueryService.getTask(f.member, task).task().version()).isEqualTo(4L);
    }


    @Test
    void filesAreQueuedOnlyOnSuccessfulCommitAndRemovedByDurableCleanup() {
        Fixture f = fixture();
        var uploaded = deliverableCommandService.createFileDeliverable(f.member, f.team, new UploadDeliverableRequest(null, "파일", null), new MockMultipartFile("file", "data.txt", "text/plain", "원본".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String key = jdbcTemplate.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, uploaded.id());
        var request = ready(f);
        jdbcTemplate.execute("ALTER TABLE activity_logs ADD CONSTRAINT reject_team_delete_audit CHECK (action <> 'TEAM_DELETED')");
        try {
            assertThatThrownBy(() -> teamDeletionService.deleteTeam(f.leader, f.team, request.id(), request.version())).isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("ALTER TABLE activity_logs DROP CONSTRAINT reject_team_delete_audit");
        }
        assertThat(localFileStore.exists(key)).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM teams WHERE id=?", Integer.class, f.team)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM file_cleanup_jobs", Integer.class)).isZero();
        teamDeletionService.deleteTeam(f.leader, f.team, request.id(), request.version());
        assertThat(localFileStore.exists(key)).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM file_cleanup_jobs", Integer.class)).isEqualTo(1);
        fileCleanupService.processDueFileCleanupJobs();
        assertThat(localFileStore.exists(key)).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM file_cleanup_jobs", Integer.class)).isZero();
    }

    @Test
    void concurrentConsentsDoNotLoseVotesOrVersionChanges() throws Exception {
        Fixture f = fixture();
        var request = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> { start.await(); return teamDeletionService.updateDeletionConsent(f.leader, request.id(), true); });
            var second = executor.submit(() -> { start.await(); return teamDeletionService.updateDeletionConsent(f.member, request.id(), true); });
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            var result = teamDeletionService.getDeletionRequest(f.leader, f.team);
            assertThat(result.members()).hasSize(2).allSatisfy(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.AGREED));
            assertThat(result.version()).isEqualTo(2L);
            assertThat(result.canDelete()).isTrue();
        } finally { start.countDown(); executor.shutdownNow(); }
    }


    @Test
    void withdrawalCommittedBeforeDeleteStopsFinalExecution() throws Exception {
        Fixture f = fixture();
        var request = ready(f);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var deletion = new TransactionTemplate(platformTransactionManager).execute(status -> {
                jdbcTemplate.queryForObject("SELECT id FROM spaces WHERE id=? FOR UPDATE", Long.class, f.space);
                teamDeletionService.updateDeletionConsent(f.member, request.id(), false);
                var future = executor.submit(() -> assertCode(
                        () -> teamDeletionService.deleteTeam(f.leader, f.team, request.id(), request.version()), "TEAM_DELETION_REQUEST_CANCELLED"));
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            deletion.get(10, TimeUnit.SECONDS);
            assertThat(teamDeletionService.getDeletionRequest(f.leader, f.team).status()).isEqualTo(TeamDeletionRequestStatus.CANCELLED);
        } finally { executor.shutdownNow(); }
    }

    @Test
    void aDelayedConsentCannotReviveAnAlreadyDeletedTeam() throws Exception {
        Fixture f = fixture();
        var request = ready(f);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var consent = new TransactionTemplate(platformTransactionManager).execute(status -> {
                teamDeletionService.deleteTeam(f.leader, f.team, request.id(), request.version());
                var future = executor.submit(() -> assertCode(
                        () -> teamDeletionService.updateDeletionConsent(f.member, request.id(), false), "TEAM_DELETION_REQUEST_NOT_FOUND"));
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            consent.get(10, TimeUnit.SECONDS);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM team_deletion_requests", Integer.class)).isZero();
        } finally { executor.shutdownNow(); }
    }

    @Test
    void deletionRequestFreezesEveryWorkWriteWhileReadsAndConsentStayAvailable() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        var text = deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(task, "텍스트", null, "내용"));
        var file = deliverableCommandService.createFileDeliverable(f.member, f.team, new UploadDeliverableRequest(task, "파일", null), testFile());
        var shared = deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(null, "공용", null, "내용"));
        long pendingTask = createTask(f);
        taskCommandService.updateTask(f.member, pendingTask, new UpdateTaskRequest(0L, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(pendingTask, "작업 결과", null, "작업 설명에 따른 결과를 작성했습니다."));
        var request = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        assertThat(request.workFrozen()).isTrue();
        assertThat(request.canDelete()).isFalse();
        mockMvc.perform(get("/api/teams/{id}/deletion-request", f.team).with(as(f.member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workFrozen").value(true))
                .andExpect(jsonPath("$.members[0].decision").value("UNANSWERED"));
        var update = jsonMapper.readValue("{\"expectedVersion\":0,\"title\":\"수정\"}", UpdateDeliverableRequest.class);
        List<Runnable> writes = List.of(
                () -> createTask(f),
                () -> taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(3L, "수정", null, null, null, null, null, null, null)),
                () -> taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(3L, null, null, null, null, null, TaskStatus.TODO, null, null)),
                () -> taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(3L, null, null, null, null, null, TaskStatus.DONE, null, null)),
                () -> taskCommandService.deleteTask(f.leader, task, 3L),
                () -> deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(task, "자료", null, "내용")),
                () -> deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(null, "공용", null, "내용")),
                () -> deliverableCommandService.createFileDeliverable(f.member, f.team, new UploadDeliverableRequest(task, "파일", null), testFile()),
                () -> deliverableCommandService.createFileDeliverable(f.member, f.team, new UploadDeliverableRequest(null, "공용 파일", null), testFile()),
                () -> deliverableCommandService.update(f.member, text.id(), update, null),
                () -> deliverableCommandService.update(f.member, shared.id(), update, null),
                () -> deliverableCommandService.update(f.leader, shared.id(), update, null),
                () -> deliverableCommandService.update(f.member, file.id(), update, testFile()),
                () -> deliverableCommandService.delete(f.member, text.id(), 0L),
                () -> deliverableCommandService.delete(f.member, file.id(), 0L),
                () -> deliverableCommandService.delete(f.member, shared.id(), 0L),
                () -> deliverableCommandService.delete(f.leader, shared.id(), 0L));
        for (Runnable write : writes) assertCode(write, "TEAM_DELETION_IN_PROGRESS");
        mockMvc.perform(patch("/api/tasks/{id}/contribution", task).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":3,\"contributionDescription\":\"동결 중 수행 설명 변경\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_DELETION_IN_PROGRESS"));
        assertThat(taskQueryService.getTasks(f.member, f.team)).hasSize(2);
        assertThat(taskQueryService.getTask(f.member, task).task().version()).isEqualTo(3L);
        assertThat(deliverableQueryService.getDeliverables(f.member, f.team, null, 0, 20, DEFAULT_SEARCH)).hasSize(4);
        try (var stream = deliverableQueryService.downloadDeliverableFile(f.member, file.id(), null).stream()) { assertThat(stream.readAllBytes()).isNotEmpty(); }
        var partial = teamDeletionService.updateDeletionConsent(f.member, request.id(), true);
        assertThat(partial.status()).isEqualTo(TeamDeletionRequestStatus.PENDING);
        assertThat(partial.workFrozen()).isTrue();
        assertCode(() -> createTask(f), "TEAM_DELETION_IN_PROGRESS");
        var ready = teamDeletionService.updateDeletionConsent(f.leader, request.id(), true);
        assertThat(ready.status()).isEqualTo(TeamDeletionRequestStatus.READY);
        assertThat(ready.canDelete()).isTrue();
        assertThat(ready.workFrozen()).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM teams WHERE id=?", Integer.class, f.team)).isEqualTo(1);
        assertThat(teamDeletionService.updateDeletionConsent(f.member, request.id(), false).workFrozen()).isFalse();
        taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(3L, "동결 해제 후 수정", null, null, null, null, null, null, null));
        deliverableCommandService.delete(f.member, shared.id(), 0L);
    }

    @Test
    void theFirstNegativeResponseCancelsImmediatelyAndRequiresAFreshRequest() {
        Fixture f = fixture();
        var request = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        var rejected = teamDeletionService.updateDeletionConsent(f.member, request.id(), false);
        assertThat(rejected.version()).isEqualTo(1L);
        assertThat(rejected.status()).isEqualTo(TeamDeletionRequestStatus.CANCELLED);
        assertThat(rejected.workFrozen()).isFalse();
        assertThat(rejected.canDelete()).isFalse();
        assertThat(rejected.members().stream().filter(m -> m.userId().equals(f.member)).findFirst().orElseThrow().decision())
                .isEqualTo(TeamDeletionConsentDecision.REJECTED);
        assertThat(rejected.members().stream().filter(m -> m.userId().equals(f.leader)).findFirst().orElseThrow().decision())
                .isEqualTo(TeamDeletionConsentDecision.UNANSWERED);
        assertThat(teamDeletionService.updateDeletionConsent(f.member, request.id(), false)).isEqualTo(rejected);
        createTask(f);
        assertCode(() -> teamDeletionService.updateDeletionConsent(f.leader, request.id(), true), "TEAM_DELETION_REQUEST_CANCELLED");
        var replacement = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        assertThat(replacement.id()).isNotEqualTo(request.id());
        assertThat(replacement.members()).allSatisfy(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
        assertThat(replacement.workFrozen()).isTrue();
        assertCode(() -> createTask(f), "TEAM_DELETION_IN_PROGRESS");
    }

    @Test
    void rolledBackRequestAndRejectionDoNotLeakFreezeState() {
        Fixture f = fixture();
        assertThatThrownBy(() -> new TransactionTemplate(platformTransactionManager).execute(status -> {
            teamDeletionService.createDeletionRequest(f.leader, f.team);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        long task = createTask(f);
        var request = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        assertThatThrownBy(() -> new TransactionTemplate(platformTransactionManager).execute(status -> {
            teamDeletionService.updateDeletionConsent(f.member, request.id(), false);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        var current = teamDeletionService.getDeletionRequest(f.leader, f.team);
        assertThat(current.status()).isEqualTo(TeamDeletionRequestStatus.PENDING);
        assertThat(current.version()).isZero();
        assertThat(current.workFrozen()).isTrue();
        assertThat(current.members()).allSatisfy(m -> assertThat(m.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
        assertCode(() -> taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(0L, "수정", null, null, null, null, null, null, null)), "TEAM_DELETION_IN_PROGRESS");
    }

    @Test
    void aNewlyApprovedMemberCannotVoteOnAnObsoleteMembershipScope() {
        Fixture f = fixture();
        var request = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        UUID newcomer = user();
        spaceMembershipRepository.save(new SpaceMembership(f.space, newcomer, SpaceMemberRole.USER));
        approveMember(f, newcomer);
        assertCode(() -> teamDeletionService.updateDeletionConsent(newcomer, request.id(), true), "TEAM_DELETION_REQUEST_INVALIDATED");
        var current = teamDeletionService.getDeletionRequest(f.leader, f.team);
        assertThat(current.status()).isEqualTo(TeamDeletionRequestStatus.INVALIDATED);
        assertThat(current.workFrozen()).isFalse();
        createTask(f);
    }

    @Test
    void requestCreationWaitsForInFlightWorkAndCapturesItsCommittedScope() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch changed = new CountDownLatch(1), release = new CountDownLatch(1), requesting = new CountDownLatch(1);
        try {
            var work = executor.submit(() -> new TransactionTemplate(platformTransactionManager).execute(status -> {
                taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(0L, "진행 중 수정", null, null, null, null, null, null, null));
                changed.countDown(); awaitLatch(release); return true;
            }));
            assertThat(changed.await(5, TimeUnit.SECONDS)).isTrue();
            var creation = executor.submit(() -> { requesting.countDown(); return teamDeletionService.createDeletionRequest(f.leader, f.team).response(); });
            assertThat(requesting.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> creation.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); work.get(10, TimeUnit.SECONDS);
            var request = creation.get(10, TimeUnit.SECONDS);
            assertThat(request.status()).isEqualTo(TeamDeletionRequestStatus.PENDING);
            assertThat(request.workFrozen()).isTrue();
            assertThat(taskQueryService.getTask(f.member, task).task().version()).isEqualTo(1L);
            assertCode(() -> taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(1L, "늦은 수정", null, null, null, null, null, null, null)), "TEAM_DELETION_IN_PROGRESS");
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test
    void workWaitingForRequestCreationSeesTheCommittedFreeze() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch working = new CountDownLatch(1);
        try {
            var work = new TransactionTemplate(platformTransactionManager).execute(status -> {
                teamDeletionService.createDeletionRequest(f.leader, f.team);
                var future = executor.submit(() -> {
                    working.countDown();
                    assertCode(() -> taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(0L, "수정", null, null, null, null, null, null, null)), "TEAM_DELETION_IN_PROGRESS");
                });
                awaitLatch(working);
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            work.get(10, TimeUnit.SECONDS);
            assertThat(taskQueryService.getTask(f.member, task).task().version()).isZero();
        } finally { executor.shutdownNow(); }
    }

    @Test @DisplayName("공용 TEXT·FILE 등록자는 본인 팀 탈퇴 후 자료를 보존하고 남은 팀원이 관리한다")
    void selfLeavePreservesCommonDeliverablesForRemainingMembers() throws Exception {
        Fixture f = fixture();
        var common = deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(null, "공용", null, "보존할 원문"));
        var file = deliverableCommandService.createFileDeliverable(f.member, f.team, new UploadDeliverableRequest(null, "공용 파일", null), testFile());
        var before = jdbcTemplate.queryForList("SELECT * FROM deliverables ORDER BY id");
        String originalKey = jdbcTemplate.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, file.id());
        var request = ready(f);

        mockMvc.perform(delete("/api/teams/{id}/members/me", f.team).with(as(f.member)).with(csrf()))
                .andExpect(status().isNoContent()).andExpect(content().string(""));

        assertThat(jdbcTemplate.queryForList("SELECT * FROM deliverables ORDER BY id")).isEqualTo(before);
        assertThat(localFileStore.exists(originalKey)).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM file_cleanup_jobs", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Integer.class, f.member)).isOne();
        assertThat(spaceMembershipRepository.existsBySpaceIdAndUserId(f.space, f.member)).isTrue();
        assertThat(teamDeletionService.getDeletionRequest(f.leader, f.team).status()).isEqualTo(TeamDeletionRequestStatus.INVALIDATED);
        assertThat(teamDeletionService.getDeletionRequest(f.leader, f.team).id()).isEqualTo(request.id());
        mockMvc.perform(get("/api/teams/{id}/deliverables", f.team).with(as(f.member)))
                .andExpect(status().isForbidden());
        assertCode(() -> deliverableQueryService.downloadDeliverableFile(f.member, file.id(), null), "FORBIDDEN");
        assertCode(() -> deliverableCommandService.delete(f.member, common.id(), 0L), "FORBIDDEN");
        var update = jsonMapper.readValue("{\"expectedVersion\":0,\"text\":\"남은 팀원이 수정\"}", UpdateDeliverableRequest.class);
        var updated = deliverableCommandService.update(f.leader, common.id(), update, null);
        assertThat(updated.authorId()).isEqualTo(f.member);
        assertThat(updated.text()).isEqualTo("남은 팀원이 수정");
        var replacement = jsonMapper.readValue("{\"expectedVersion\":0}", UpdateDeliverableRequest.class);
        var replaced = deliverableCommandService.update(f.leader, file.id(), replacement,
                new MockMultipartFile("file", "replacement.txt", "text/plain", "공동 교체".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(replaced.authorId()).isEqualTo(f.member);
        try (var stream = deliverableQueryService.downloadDeliverableFile(f.leader, file.id(), null).stream()) {
            assertThat(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("공동 교체");
        }
        deliverableCommandService.delete(f.leader, updated.id(), updated.version());
        deliverableCommandService.delete(f.leader, replaced.id(), replaced.version());
        fileCleanupService.processDueFileCleanupJobs();
        assertThat(deliverableQueryService.getDeliverables(f.leader, f.team, null, 0, 20, DEFAULT_SEARCH)).isEmpty();
        assertThat(localFileStore.exists(originalKey)).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM file_cleanup_jobs", Integer.class)).isZero();
    }

    @ParameterizedTest @EnumSource(value = TaskStatus.class, names = "DONE", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("미완료 담당 작업이 남아 있으면 인계 대상 없이 탈퇴할 수 없다")
    void assignedWorkStillBlocksSelfLeave(TaskStatus status) throws Exception {
        Fixture f = fixture();
        long taskId = createTask(f);
        jdbcTemplate.update("UPDATE tasks SET status=?, completed_at=CASE WHEN ?='DONE' THEN now() ELSE NULL END WHERE id=?",
                status.name(), status.name(), taskId);
        deliverableCommandService.createTextDeliverable(f.member, f.team, new CreateDeliverableRequest(null, "공용", null, "보존할 본문"));
        var tasksBefore = jdbcTemplate.queryForList("SELECT * FROM tasks ORDER BY id");
        var membersBefore = jdbcTemplate.queryForList("SELECT * FROM team_memberships ORDER BY id");
        var deliverablesBefore = jdbcTemplate.queryForList("SELECT * FROM deliverables ORDER BY id");
        mockMvc.perform(delete("/api/teams/{id}/members/me", f.team).with(as(f.member)).with(csrf()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_LEAVE_HAS_DEPENDENCIES"))
                .andExpect(jsonPath("$.message").value("담당 작업을 먼저 정리해야 합니다."));
        assertThat(jdbcTemplate.queryForList("SELECT * FROM tasks ORDER BY id")).isEqualTo(tasksBefore);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM team_memberships ORDER BY id")).isEqualTo(membersBefore);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM deliverables ORDER BY id")).isEqualTo(deliverablesBefore);
    }

    @Test
    void leaveWaitsForAssigneeChangeAndThenRejectsTheNewDependency() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        UUID departing = user();
        spaceMembershipRepository.save(new SpaceMembership(f.space, departing, SpaceMemberRole.USER));
        approveMember(f, departing);
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch leaving = new CountDownLatch(1);
        try {
            var leave = new TransactionTemplate(platformTransactionManager).execute(status -> {
                taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, null,
                        List.of(new TaskAssigneeRequest(f.member, 50), new TaskAssigneeRequest(departing, 50)), null));
                var future = executor.submit(() -> { leaving.countDown(); assertCode(() -> teamLeaveService.leaveTeam(departing, f.team, null, null), "TEAM_LEAVE_HAS_DEPENDENCIES"); });
                awaitLatch(leaving);
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            leave.get(10, TimeUnit.SECONDS);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM team_memberships WHERE team_id=? AND user_id=?", Integer.class, f.team, departing)).isEqualTo(1);
        } finally { executor.shutdownNow(); }
    }

    @Test
    void assigneeChangeWaitingForLeaveRechecksCurrentMembership() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        UUID departing = user();
        spaceMembershipRepository.save(new SpaceMembership(f.space, departing, SpaceMemberRole.USER));
        approveMember(f, departing);
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch assigning = new CountDownLatch(1);
        try {
            var assignment = new TransactionTemplate(platformTransactionManager).execute(status -> {
                teamLeaveService.leaveTeam(departing, f.team, null, null);
                var future = executor.submit(() -> {
                    assigning.countDown();
                    assertCode(() -> taskCommandService.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, null,
                            List.of(new TaskAssigneeRequest(f.member, 50), new TaskAssigneeRequest(departing, 50)), null)), "INVALID_TASK_ASSIGNEES");
                });
                awaitLatch(assigning);
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            assignment.get(10, TimeUnit.SECONDS);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM task_assignments WHERE task_id=? AND user_id=?", Integer.class, task, departing)).isZero();
            assertThat(taskQueryService.getTask(f.member, task).task().version()).isZero();
        } finally { executor.shutdownNow(); }
    }

    private MockMultipartFile testFile() {
        return new MockMultipartFile("file", "work.txt", "text/plain", "작업 파일".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("latch timeout");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt(); throw new IllegalStateException(error);
        }
    }

    private Fixture fixture() {
        UUID leader = user(), member = user();
        var now = LocalDateTime.now(ZoneOffset.ofHours(9));
        Space space = spaceService.createSpace(leader, "팀 계약", null, now.minusDays(1), now.plusDays(30));
        spaceService.updateTeamBuildingPeriod(leader, space.getId(), now.minusHours(1), now.plusDays(1), 0L);
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        long team = teamService.createTeam(leader, space.getId(), "팀").id();
        Fixture f = new Fixture(leader, member, space.getId(), team);
        approveMember(f, member);
        return f;
    }

    private void approveMember(Fixture f, UUID member) {
        long application = teamApplicationService.apply(member, f.team).getId();
        teamApplicationService.decideApplication(f.leader, application, TeamMembershipStatus.APPROVED);
    }

    private UUID user() {
        String subject = UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject, subject+"@example.com", "사용자")).id();
    }

    private long createTask(Fixture f) {
        return taskCommandService.createTask(f.member, f.team, new CreateTaskRequest("작업", "설명", 90,
                (LocalDateTime.now(ZoneOffset.ofHours(9)).plusDays(5)).minusDays(1),
                LocalDateTime.now(ZoneOffset.ofHours(9)).plusDays(5), List.of(new TaskAssigneeRequest(f.member, 100)))).id();
    }

    private TeamDeletionRequestResponse ready(Fixture f) {
        var request = teamDeletionService.createDeletionRequest(f.leader, f.team).response();
        teamDeletionService.updateDeletionConsent(f.leader, request.id(), true);
        return teamDeletionService.updateDeletionConsent(f.member, request.id(), true);
    }

    private void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getCode()).isEqualTo(code));
    }

    private RequestPostProcessor as(UUID id) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(id.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private record Fixture(UUID leader, UUID member, Long space, Long team) { }
    private static Path tempRoot() {
        try { return Files.createTempDirectory("fairplay-team-lifecycle-"); }
        catch (java.io.IOException error) { throw new IllegalStateException(error); }
    }
    @AfterAll static void removeTestFiles() throws Exception {
        try (var paths = Files.walk(ROOT)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
