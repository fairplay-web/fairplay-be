package com.fairplay.team;

import com.fairplay.approval.service.ApprovalService;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.service.DeliverableService;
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
import com.fairplay.task.service.TaskService;
import com.fairplay.team.dto.response.TeamDeletionRequestResponse;
import com.fairplay.team.entity.TeamDeletionRequestStatus;
import com.fairplay.team.entity.TeamDeletionConsentDecision;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamLeaveService;
import com.fairplay.team.service.TeamService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class TeamLifecycleContractIntegrationTest extends PostgresIntegrationTest {
    private static final Path ROOT = tempRoot();
    @DynamicPropertySource static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.deliverables.storage-root", ROOT::toString);
    }
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired SpaceService spaces;
    @Autowired TeamService teams;
    @Autowired TeamDeletionService teamDeletions;
    @Autowired TeamLeaveService teamLeaves;
    @Autowired TaskService tasks;
    @Autowired ApprovalService approvals;
    @Autowired DeliverableService deliverables;
    @Autowired SpaceMembershipRepository spaceMembers;
    @Autowired FileCleanupService cleanup;
    @Autowired LocalFileStore files;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper mapper;

    @Test
    void unansweredVotesFreezeWorkAndWithdrawalCancelsWithoutReusingVotes() throws Exception {
        Fixture f = fixture();
        var created = teamDeletions.createDeletionRequest(f.leader, f.team);
        assertThat(created.created()).isTrue();
        var request = created.response();
        assertThat(request.members()).allSatisfy(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
        assertThat(request.workFrozen()).isTrue();
        assertThat(request.members()).hasSize(2).allSatisfy(member -> {
            assertThat(member.consentedAt()).isNull();
            assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED);
        });
        mvc.perform(post("/api/teams/{id}/deletion-requests", f.team).with(as(f.leader)).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(request.id()));
        var consented = teamDeletions.updateDeletionConsent(f.member, request.id(), true);
        var repeated = teamDeletions.updateDeletionConsent(f.member, request.id(), true);
        assertThat(repeated).isEqualTo(consented);
        teamDeletions.updateDeletionConsent(f.leader, request.id(), true);
        assertThat(teamDeletions.getDeletionRequest(f.member, f.team).canDelete()).isFalse();
        assertCode(() -> teamDeletions.deleteTeam(f.leader, f.team, request.id(), 0L), "VERSION_CONFLICT");
        var withdrawn = teamDeletions.updateDeletionConsent(f.member, request.id(), false);
        assertThat(withdrawn.status()).isEqualTo(TeamDeletionRequestStatus.CANCELLED);
        assertThat(withdrawn.workFrozen()).isFalse();
        assertThat(withdrawn.members()).filteredOn(member -> member.userId().equals(f.member))
                .singleElement().satisfies(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.REJECTED));
        assertThat(withdrawn.members().stream().filter(m -> m.userId().equals(f.member)).findFirst().orElseThrow().consentedAt()).isNull();
        assertThat(teamDeletions.updateDeletionConsent(f.member, request.id(), false)).isEqualTo(withdrawn);
        assertCode(() -> teamDeletions.deleteTeam(f.leader, f.team, request.id(), withdrawn.version()), "TEAM_DELETION_REQUEST_CANCELLED");
        assertCode(() -> teamDeletions.updateDeletionConsent(f.member, request.id(), true), "TEAM_DELETION_REQUEST_CANCELLED");
        var replacement = teamDeletions.createDeletionRequest(f.leader, f.team);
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
        spaceMembers.save(new SpaceMembership(f.space, manager, SpaceMemberRole.MANAGER));
        UUID pending = user();
        spaceMembers.save(new SpaceMembership(f.space, pending, SpaceMemberRole.USER));
        teams.apply(pending, f.team);
        var request = teamDeletions.createDeletionRequest(f.leader, f.team).response();
        for (UUID denied : List.of(manager, pending)) {
            mvc.perform(get("/api/teams/{id}/deletion-request", f.team).with(as(denied)))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/team-deletion-requests/{id}/consent", request.id()).with(as(denied)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"agree\":true}"))
                    .andExpect(status().isForbidden());
            mvc.perform(delete("/api/teams/{id}/members/me", f.team).with(as(denied)).with(csrf()))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/teams/{id}/deletion-requests", f.team).with(as(f.member)).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/teams/{id}/deletion-request", f.team)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/teams/{id}/deletion-requests", f.team).with(as(f.leader)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_CSRF_TOKEN"));
        for (String body : List.of("{}", "{\"agree\":null}", "{\"agree\":{}}")) {
            mvc.perform(put("/api/team-deletion-requests/{id}/consent", request.id()).with(as(f.member)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(delete("/api/teams/{id}", f.team).with(as(f.leader)).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/teams/{id}", f.team).with(as(f.leader)).with(csrf())
                        .param("deletionRequestId", request.id().toString()).param("expectedVersion", "-1"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/teams/{id}/deletion-request", 99999999L).with(as(f.leader)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEAM_NOT_FOUND"));
        mvc.perform(get("/api/teams/{id}/deletion-request", -1).with(as(f.leader))).andExpect(status().isBadRequest());
    }

    @Test
    void membershipLeaveAndRejoinInvalidatePreviousDeletionConsent() {
        Fixture f = fixture();
        var request = ready(f);
        teamLeaves.leaveTeam(f.member, f.team, null);
        assertThat(teamDeletions.getDeletionRequest(f.leader, f.team).status()).isEqualTo(TeamDeletionRequestStatus.INVALIDATED);
        approveMember(f, f.member);
        assertThat(teamDeletions.getDeletionRequest(f.leader, f.team).status()).isEqualTo(TeamDeletionRequestStatus.INVALIDATED);
        assertCode(() -> teamDeletions.updateDeletionConsent(f.member, request.id(), true), "TEAM_DELETION_REQUEST_INVALIDATED");
        var replacement = teamDeletions.createDeletionRequest(f.leader, f.team);
        assertThat(replacement.created()).isTrue();
        assertThat(replacement.response().members()).allSatisfy(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
        assertThat(replacement.response().id()).isNotEqualTo(request.id());
        assertCode(() -> teamDeletions.deleteTeam(f.leader, f.team, request.id(), request.version()), "TEAM_DELETION_REQUEST_INVALIDATED");
    }

    @Test
    void membershipFreezeBlocksChangesButAllowsProgressReads() {
        Fixture f = fixture();
        var request = ready(f);
        jdbc.update("UPDATE spaces SET membership_locked_at=? WHERE id=?", OffsetDateTime.now(ZoneOffset.UTC), f.space);
        assertThat(teamDeletions.getDeletionRequest(f.leader, f.team).canDelete()).isFalse();
        assertCode(() -> teamDeletions.createDeletionRequest(f.leader, f.team), "MEMBERSHIP_LOCKED");
        assertCode(() -> teamDeletions.updateDeletionConsent(f.member, request.id(), true), "MEMBERSHIP_LOCKED");
        assertCode(() -> teamDeletions.deleteTeam(f.leader, f.team, request.id(), request.version()), "MEMBERSHIP_LOCKED");
        assertCode(() -> teamLeaves.leaveTeam(f.member, f.team, null), "MEMBERSHIP_LOCKED");
        // Rejection only cancels the request; it must remain possible to release a work freeze after MID.
        assertThat(teamDeletions.updateDeletionConsent(f.member, request.id(), false).status()).isEqualTo(TeamDeletionRequestStatus.CANCELLED);
        assertThat(teamDeletions.getDeletionRequest(f.leader, f.team).workFrozen()).isFalse();
    }

    @Test
    void aSingleMemberMustUseExplicitConsentAndTeamDeletion() {
        Fixture f = fixture();
        teamLeaves.leaveTeam(f.member, f.team, null);
        assertCode(() -> teamLeaves.leaveTeam(f.leader, f.team, null), "LAST_MEMBER_MUST_DELETE_TEAM");
        var request = teamDeletions.createDeletionRequest(f.leader, f.team).response();
        assertThat(request.members()).hasSize(1);
        assertCode(() -> teamDeletions.deleteTeam(f.leader, f.team, request.id(), request.version()), "TEAM_DELETION_CONSENT_INCOMPLETE");
        var consented = teamDeletions.updateDeletionConsent(f.leader, request.id(), true);
        teamDeletions.deleteTeam(f.leader, f.team, request.id(), consented.version());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM space_memberships", Integer.class)).isEqualTo(2);
    }

    @Test
    void deputySuccessionAndRegularMemberInputKeepRolesConsistent() {
        Fixture f = fixture();
        teams.assignDeputy(f.leader, f.team, f.member);
        assertCode(() -> teamLeaves.leaveTeam(f.member, f.team, f.leader), "INVALID_REQUEST");
        assertCode(() -> teamLeaves.leaveTeam(f.leader, f.team, f.leader), "INVALID_NEXT_LEADER");
        assertCode(() -> teamLeaves.leaveTeam(f.leader, f.team, UUID.randomUUID()), "INVALID_NEXT_LEADER");
        teamLeaves.leaveTeam(f.leader, f.team, f.member);
        assertThat(jdbc.queryForObject("SELECT leader_id FROM teams WHERE id=?", UUID.class, f.team)).isEqualTo(f.member);
        assertThat(jdbc.queryForObject("SELECT deputy_id FROM teams WHERE id=?", UUID.class, f.team)).isNull();
    }

    @Test
    void aNonDeputySuccessorPreservesTheDeputyAndDeputyLeaveClearsIt() {
        Fixture f = fixture();
        UUID successor = user();
        spaceMembers.save(new SpaceMembership(f.space, successor, SpaceMemberRole.USER));
        approveMember(f, successor);
        teams.assignDeputy(f.leader, f.team, f.member);
        teamLeaves.leaveTeam(f.leader, f.team, successor);
        assertThat(jdbc.queryForObject("SELECT deputy_id FROM teams WHERE id=?", UUID.class, f.team)).isEqualTo(f.member);
        teamLeaves.leaveTeam(f.member, f.team, null);
        assertThat(jdbc.queryForObject("SELECT deputy_id FROM teams WHERE id=?", UUID.class, f.team)).isNull();
    }


    @Test
    void pendingReviewIsFrozenAndTeamDeletionCascadesApproval() {
        Fixture f = fixture();
        long task = createTask(f);
        tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        deliverables.create(f.member, f.team, new CreateDeliverableRequest(task, "원본", null,
                DeliverableCategory.DEVELOPMENT, "내용"));
        var approval = approvals.requestCompletion(f.member, task, 2L);
        var frozen = ready(f);
        assertCode(() -> approvals.approve(f.leader, approval.id()), "TEAM_DELETION_IN_PROGRESS");
        teamDeletions.updateDeletionConsent(f.member, frozen.id(), false);
        approvals.approve(f.leader, approval.id());
        var request = ready(f);
        assertCode(() -> teamLeaves.leaveTeam(f.member, f.team, null), "TEAM_LEAVE_HAS_DEPENDENCIES");
        teamDeletions.deleteTeam(f.leader, f.team, request.id(), request.version());
        for (String table : List.of("teams", "team_memberships", "tasks", "task_assignments", "deliverables",
                "task_approvals", "team_deletion_requests", "team_deletion_consents")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM activity_logs", Integer.class)).isPositive();
    }

    @Test
    void oneMemberBlocksTaskWritesButStillAllowsReadingAndCleanup() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        jdbc.update("UPDATE tasks SET completion_reviewer_id=?, status='IN_PROGRESS' WHERE id=?", f.member, task);
        teamLeaves.leaveTeam(f.leader, f.team, f.member);
        for (String change : List.of("\"title\":\"수정\"", "\"status\":\"TODO\"")) {
            mvc.perform(patch("/api/tasks/{id}", task).with(as(f.member)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,"+change+"}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        }
        mvc.perform(patch("/api/tasks/{id}", task).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"completionReviewerId\":\""+f.member+"\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        mvc.perform(patch("/api/tasks/{id}/contribution", task).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"contributionDescription\":\"최소 인원 검증 설명\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        assertCode(() -> createTask(f), "INSUFFICIENT_TEAM_MEMBERS");
        assertCode(() -> approvals.requestCompletion(f.member, task, 0L), "INSUFFICIENT_TEAM_MEMBERS");
        mvc.perform(patch("/api/tasks/{id}", task).with(as(f.leader)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"수정\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/tasks/{id}", task).with(as(f.member))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"수정\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/tasks/{id}", task).with(as(f.member))).andExpect(status().isOk());
        assertThat(tasks.getTask(f.member, task).task().version()).isZero();
        mvc.perform(delete("/api/tasks/{id}", task).param("expectedVersion", "0").with(as(f.member)).with(csrf()))
                .andExpect(status().isNoContent());
    }

    @Test
    void oneMemberBlocksLinkedTextAndFileWritesButNotSharedMaterialsOrCleanup() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        var linkedText = deliverables.create(f.member, f.team, new CreateDeliverableRequest(task, "원본 텍스트", null,
                DeliverableCategory.OTHER, "원본"));
        var linkedFile = deliverables.upload(f.member, f.team, new UploadDeliverableRequest(task, "원본 파일", null,
                DeliverableCategory.OTHER), new MockMultipartFile("file", "old.txt", "text/plain", "원본 파일".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String originalKey = jdbc.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, linkedFile.id());
        jdbc.update("UPDATE tasks SET completion_reviewer_id=? WHERE id=?", f.member, task);
        teamLeaves.leaveTeam(f.leader, f.team, f.member);
        mvc.perform(post("/api/teams/{teamId}/deliverables", f.team).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"taskId\":"+task+",\"title\":\"자료\",\"category\":\"OTHER\",\"text\":\"내용\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        mvc.perform(multipart("/api/teams/{teamId}/deliverables/files", f.team)
                        .file(new MockMultipartFile("file", "new.txt", "text/plain", "새 파일".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .file(new MockMultipartFile("metadata", "", "application/json", mapper.writeValueAsBytes(new UploadDeliverableRequest(task, "새 파일", null, DeliverableCategory.OTHER))))
                        .with(as(f.member)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        for (long id : List.of(linkedText.id(), linkedFile.id())) {
            mvc.perform(patch("/api/deliverables/{id}", id).with(as(f.member)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"수정\"}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        }
        mvc.perform(multipart(org.springframework.http.HttpMethod.PATCH, "/api/deliverables/{id}", linkedFile.id())
                        .file(new MockMultipartFile("metadata", "", "application/json", "{\"expectedVersion\":0}".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .file(new MockMultipartFile("file", "replacement.txt", "text/plain", "교체 파일".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .with(as(f.member)).with(csrf().asHeader()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_TEAM_MEMBERS"));
        assertThat(tasks.getTask(f.member, task).task().version()).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, linkedFile.id())).isEqualTo(originalKey);
        assertThat(files.exists(originalKey)).isTrue();
        mvc.perform(get("/api/teams/{teamId}/deliverables", f.team).with(as(f.member))).andExpect(status().isOk());
        mvc.perform(get("/api/deliverables/{id}/file", linkedFile.id()).with(as(f.member))).andExpect(status().isOk());
        var shared = deliverables.create(f.member, f.team, new CreateDeliverableRequest(null, "공용 자료", null,
                DeliverableCategory.OTHER, "내용"));
        mvc.perform(patch("/api/deliverables/{id}", shared.id()).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"공용 수정\"}"))
                .andExpect(status().isOk());
        for (long id : List.of(linkedText.id(), linkedFile.id())) {
            mvc.perform(delete("/api/deliverables/{id}", id).param("expectedVersion", "0").with(as(f.member)).with(csrf()))
                    .andExpect(status().isNoContent());
        }
        tasks.deleteTask(f.member, task, 4L);
    }

    @Test
    void workWritesResumeWhenAnotherMemberIsApproved() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        jdbc.update("UPDATE tasks SET completion_reviewer_id=? WHERE id=?", f.member, task);
        teamLeaves.leaveTeam(f.leader, f.team, f.member);
        assertCode(() -> tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, null, null, f.member)), "INSUFFICIENT_TEAM_MEMBERS");
        long application = teams.apply(f.leader, f.team).getId();
        teams.decideApplication(f.member, application, TeamMembershipStatus.APPROVED);
        tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, null, null, f.leader));
        tasks.updateTask(f.member, task, new UpdateTaskRequest(1L, "다시 수정", null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        var created = deliverables.create(f.member, f.team, new CreateDeliverableRequest(task, "다시 등록", null,
                DeliverableCategory.OTHER, "내용"));
        mvc.perform(patch("/api/deliverables/{id}", created.id()).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"다시 수정\"}"))
                .andExpect(status().isOk());
        assertThat(tasks.getTask(f.member, task).task().version()).isEqualTo(4L);
    }

    @Test
    void anApprovedNonAssigneeReviewerCanLeaveAfterTheDecision() {
        Fixture f = fixture();
        long task = createTask(f);
        tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        deliverables.create(f.member, f.team, new CreateDeliverableRequest(task, "작업 결과", null,
                DeliverableCategory.DEVELOPMENT, "작업 설명에 따른 결과를 작성했습니다."));
        var request = approvals.requestCompletion(f.member, task, 2L);
        assertCode(() -> teamLeaves.leaveTeam(f.leader, f.team, f.member), "TEAM_LEAVE_HAS_DEPENDENCIES");
        approvals.approve(f.leader, request.id());
        teamLeaves.leaveTeam(f.leader, f.team, f.member);
        assertThat(tasks.getTask(f.member, task).task().status()).isEqualTo(TaskStatus.DONE);
    }

    @Test
    void filesAreQueuedOnlyOnSuccessfulCommitAndRemovedByDurableCleanup() {
        Fixture f = fixture();
        var uploaded = deliverables.upload(f.member, f.team, new UploadDeliverableRequest(null, "파일", null,
                DeliverableCategory.OTHER), new MockMultipartFile("file", "data.txt", "text/plain", "원본".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String key = jdbc.queryForObject("SELECT file_key FROM deliverables WHERE id=?", String.class, uploaded.id());
        var request = ready(f);
        jdbc.execute("ALTER TABLE activity_logs ADD CONSTRAINT reject_team_delete_audit CHECK (action <> 'TEAM_DELETED')");
        try {
            assertThatThrownBy(() -> teamDeletions.deleteTeam(f.leader, f.team, request.id(), request.version())).isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.execute("ALTER TABLE activity_logs DROP CONSTRAINT reject_team_delete_audit");
        }
        assertThat(files.exists(key)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams WHERE id=?", Integer.class, f.team)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_cleanup_jobs", Integer.class)).isZero();
        teamDeletions.deleteTeam(f.leader, f.team, request.id(), request.version());
        assertThat(files.exists(key)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_cleanup_jobs", Integer.class)).isEqualTo(1);
        cleanup.processDueFileCleanupJobs();
        assertThat(files.exists(key)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_cleanup_jobs", Integer.class)).isZero();
    }

    @Test
    void concurrentConsentsDoNotLoseVotesOrVersionChanges() throws Exception {
        Fixture f = fixture();
        var request = teamDeletions.createDeletionRequest(f.leader, f.team).response();
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> { start.await(); return teamDeletions.updateDeletionConsent(f.leader, request.id(), true); });
            var second = executor.submit(() -> { start.await(); return teamDeletions.updateDeletionConsent(f.member, request.id(), true); });
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            var result = teamDeletions.getDeletionRequest(f.leader, f.team);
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
            var deletion = new TransactionTemplate(transactions).execute(status -> {
                jdbc.queryForObject("SELECT id FROM spaces WHERE id=? FOR UPDATE", Long.class, f.space);
                teamDeletions.updateDeletionConsent(f.member, request.id(), false);
                var future = executor.submit(() -> assertCode(
                        () -> teamDeletions.deleteTeam(f.leader, f.team, request.id(), request.version()), "TEAM_DELETION_REQUEST_CANCELLED"));
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            deletion.get(10, TimeUnit.SECONDS);
            assertThat(teamDeletions.getDeletionRequest(f.leader, f.team).status()).isEqualTo(TeamDeletionRequestStatus.CANCELLED);
        } finally { executor.shutdownNow(); }
    }

    @Test
    void aDelayedConsentCannotReviveAnAlreadyDeletedTeam() throws Exception {
        Fixture f = fixture();
        var request = ready(f);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var consent = new TransactionTemplate(transactions).execute(status -> {
                teamDeletions.deleteTeam(f.leader, f.team, request.id(), request.version());
                var future = executor.submit(() -> assertCode(
                        () -> teamDeletions.updateDeletionConsent(f.member, request.id(), false), "TEAM_DELETION_REQUEST_NOT_FOUND"));
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            consent.get(10, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM team_deletion_requests", Integer.class)).isZero();
        } finally { executor.shutdownNow(); }
    }

    @Test
    void deletionRequestFreezesEveryWorkWriteWhileReadsAndConsentStayAvailable() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        var text = deliverables.create(f.member, f.team, new CreateDeliverableRequest(task, "텍스트", null,
                DeliverableCategory.OTHER, "내용"));
        var file = deliverables.upload(f.member, f.team, new UploadDeliverableRequest(task, "파일", null,
                DeliverableCategory.OTHER), testFile());
        var shared = deliverables.create(f.member, f.team, new CreateDeliverableRequest(null, "공용", null,
                DeliverableCategory.OTHER, "내용"));
        long pendingTask = createTask(f);
        tasks.updateTask(f.member, pendingTask, new UpdateTaskRequest(0L, null, null, null, null, null, TaskStatus.IN_PROGRESS, null, null));
        deliverables.create(f.member, f.team, new CreateDeliverableRequest(pendingTask, "작업 결과", null,
                DeliverableCategory.DEVELOPMENT, "작업 설명에 따른 결과를 작성했습니다."));
        var pending = approvals.requestCompletion(f.member, pendingTask, 2L);
        var request = teamDeletions.createDeletionRequest(f.leader, f.team).response();
        assertThat(request.workFrozen()).isTrue();
        assertThat(request.canDelete()).isFalse();
        mvc.perform(get("/api/teams/{id}/deletion-request", f.team).with(as(f.member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workFrozen").value(true))
                .andExpect(jsonPath("$.members[0].decision").value("UNANSWERED"));
        var update = mapper.readValue("{\"expectedVersion\":0,\"title\":\"수정\"}", UpdateDeliverableRequest.class);
        List<Runnable> writes = List.of(
                () -> createTask(f),
                () -> tasks.updateTask(f.member, task, new UpdateTaskRequest(3L, "수정", null, null, null, null, null, null, null)),
                () -> tasks.updateTask(f.member, task, new UpdateTaskRequest(3L, null, null, null, null, null, TaskStatus.TODO, null, null)),
                () -> tasks.updateTask(f.member, task, new UpdateTaskRequest(3L, null, null, null, null, null, null, null, f.leader)),
                () -> tasks.deleteTask(f.leader, task, 3L),
                () -> approvals.requestCompletion(f.member, task, 3L),
                () -> approvals.approve(f.leader, pending.id()),
                () -> approvals.reject(f.leader, pending.id(), "검토 결과 반려합니다"),
                () -> deliverables.create(f.member, f.team, new CreateDeliverableRequest(task, "자료", null, DeliverableCategory.OTHER, "내용")),
                () -> deliverables.create(f.member, f.team, new CreateDeliverableRequest(null, "공용", null, DeliverableCategory.OTHER, "내용")),
                () -> deliverables.upload(f.member, f.team, new UploadDeliverableRequest(task, "파일", null, DeliverableCategory.OTHER), testFile()),
                () -> deliverables.upload(f.member, f.team, new UploadDeliverableRequest(null, "공용 파일", null, DeliverableCategory.OTHER), testFile()),
                () -> deliverables.update(f.member, text.id(), update, null),
                () -> deliverables.update(f.member, shared.id(), update, null),
                () -> deliverables.update(f.member, file.id(), update, testFile()),
                () -> deliverables.delete(f.member, text.id(), 0L),
                () -> deliverables.delete(f.member, file.id(), 0L),
                () -> deliverables.delete(f.member, shared.id(), 0L));
        for (Runnable write : writes) assertCode(write, "TEAM_DELETION_IN_PROGRESS");
        mvc.perform(patch("/api/tasks/{id}/contribution", task).with(as(f.member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":3,\"contributionDescription\":\"동결 중 수행 설명 변경\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_DELETION_IN_PROGRESS"));
        assertThat(tasks.getTasks(f.member, f.team)).hasSize(2);
        assertThat(tasks.getTask(f.member, task).task().version()).isEqualTo(3L);
        assertThat(deliverables.list(f.member, f.team, null, 0, 20)).hasSize(4);
        try (var stream = deliverables.download(f.member, file.id()).stream()) { assertThat(stream.readAllBytes()).isNotEmpty(); }
        var partial = teamDeletions.updateDeletionConsent(f.member, request.id(), true);
        assertThat(partial.status()).isEqualTo(TeamDeletionRequestStatus.PENDING);
        assertThat(partial.workFrozen()).isTrue();
        assertCode(() -> createTask(f), "TEAM_DELETION_IN_PROGRESS");
        var ready = teamDeletions.updateDeletionConsent(f.leader, request.id(), true);
        assertThat(ready.status()).isEqualTo(TeamDeletionRequestStatus.READY);
        assertThat(ready.canDelete()).isTrue();
        assertThat(ready.workFrozen()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM teams WHERE id=?", Integer.class, f.team)).isEqualTo(1);
        assertThat(teamDeletions.updateDeletionConsent(f.member, request.id(), false).workFrozen()).isFalse();
        tasks.updateTask(f.member, task, new UpdateTaskRequest(3L, "동결 해제 후 수정", null, null, null, null, null, null, null));
        approvals.approve(f.leader, pending.id());
        deliverables.delete(f.member, shared.id(), 0L);
    }

    @Test
    void theFirstNegativeResponseCancelsImmediatelyAndRequiresAFreshRequest() {
        Fixture f = fixture();
        var request = teamDeletions.createDeletionRequest(f.leader, f.team).response();
        var rejected = teamDeletions.updateDeletionConsent(f.member, request.id(), false);
        assertThat(rejected.version()).isEqualTo(1L);
        assertThat(rejected.status()).isEqualTo(TeamDeletionRequestStatus.CANCELLED);
        assertThat(rejected.workFrozen()).isFalse();
        assertThat(rejected.canDelete()).isFalse();
        assertThat(rejected.members().stream().filter(m -> m.userId().equals(f.member)).findFirst().orElseThrow().decision())
                .isEqualTo(TeamDeletionConsentDecision.REJECTED);
        assertThat(rejected.members().stream().filter(m -> m.userId().equals(f.leader)).findFirst().orElseThrow().decision())
                .isEqualTo(TeamDeletionConsentDecision.UNANSWERED);
        assertThat(teamDeletions.updateDeletionConsent(f.member, request.id(), false)).isEqualTo(rejected);
        createTask(f);
        assertCode(() -> teamDeletions.updateDeletionConsent(f.leader, request.id(), true), "TEAM_DELETION_REQUEST_CANCELLED");
        var replacement = teamDeletions.createDeletionRequest(f.leader, f.team).response();
        assertThat(replacement.id()).isNotEqualTo(request.id());
        assertThat(replacement.members()).allSatisfy(member -> assertThat(member.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
        assertThat(replacement.workFrozen()).isTrue();
        assertCode(() -> createTask(f), "TEAM_DELETION_IN_PROGRESS");
    }

    @Test
    void rolledBackRequestAndRejectionDoNotLeakFreezeState() {
        Fixture f = fixture();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(status -> {
            teamDeletions.createDeletionRequest(f.leader, f.team);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        long task = createTask(f);
        var request = teamDeletions.createDeletionRequest(f.leader, f.team).response();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(status -> {
            teamDeletions.updateDeletionConsent(f.member, request.id(), false);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        var current = teamDeletions.getDeletionRequest(f.leader, f.team);
        assertThat(current.status()).isEqualTo(TeamDeletionRequestStatus.PENDING);
        assertThat(current.version()).isZero();
        assertThat(current.workFrozen()).isTrue();
        assertThat(current.members()).allSatisfy(m -> assertThat(m.decision()).isEqualTo(TeamDeletionConsentDecision.UNANSWERED));
        assertCode(() -> tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, "수정", null, null, null, null, null, null, null)), "TEAM_DELETION_IN_PROGRESS");
    }

    @Test
    void aNewlyApprovedMemberCannotVoteOnAnObsoleteMembershipScope() {
        Fixture f = fixture();
        var request = teamDeletions.createDeletionRequest(f.leader, f.team).response();
        UUID newcomer = user();
        spaceMembers.save(new SpaceMembership(f.space, newcomer, SpaceMemberRole.USER));
        approveMember(f, newcomer);
        assertCode(() -> teamDeletions.updateDeletionConsent(newcomer, request.id(), true), "TEAM_DELETION_REQUEST_INVALIDATED");
        var current = teamDeletions.getDeletionRequest(f.leader, f.team);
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
            var work = executor.submit(() -> new TransactionTemplate(transactions).execute(status -> {
                tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, "진행 중 수정", null, null, null, null, null, null, null));
                changed.countDown(); awaitLatch(release); return true;
            }));
            assertThat(changed.await(5, TimeUnit.SECONDS)).isTrue();
            var creation = executor.submit(() -> { requesting.countDown(); return teamDeletions.createDeletionRequest(f.leader, f.team).response(); });
            assertThat(requesting.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> creation.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); work.get(10, TimeUnit.SECONDS);
            var request = creation.get(10, TimeUnit.SECONDS);
            assertThat(request.status()).isEqualTo(TeamDeletionRequestStatus.PENDING);
            assertThat(request.workFrozen()).isTrue();
            assertThat(tasks.getTask(f.member, task).task().version()).isEqualTo(1L);
            assertCode(() -> tasks.updateTask(f.member, task, new UpdateTaskRequest(1L, "늦은 수정", null, null, null, null, null, null, null)), "TEAM_DELETION_IN_PROGRESS");
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test
    void workWaitingForRequestCreationSeesTheCommittedFreeze() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch working = new CountDownLatch(1);
        try {
            var work = new TransactionTemplate(transactions).execute(status -> {
                teamDeletions.createDeletionRequest(f.leader, f.team);
                var future = executor.submit(() -> {
                    working.countDown();
                    assertCode(() -> tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, "수정", null, null, null, null, null, null, null)), "TEAM_DELETION_IN_PROGRESS");
                });
                awaitLatch(working);
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            work.get(10, TimeUnit.SECONDS);
            assertThat(tasks.getTask(f.member, task).task().version()).isZero();
        } finally { executor.shutdownNow(); }
    }

    @Test
    void leaveWaitsForAssigneeChangeAndThenRejectsTheNewDependency() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        UUID departing = user();
        spaceMembers.save(new SpaceMembership(f.space, departing, SpaceMemberRole.USER));
        approveMember(f, departing);
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch leaving = new CountDownLatch(1);
        try {
            var leave = new TransactionTemplate(transactions).execute(status -> {
                tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, null,
                        List.of(new TaskAssigneeRequest(f.member, 50), new TaskAssigneeRequest(departing, 50)), null));
                var future = executor.submit(() -> { leaving.countDown(); assertCode(() -> teamLeaves.leaveTeam(departing, f.team, null), "TEAM_LEAVE_HAS_DEPENDENCIES"); });
                awaitLatch(leaving);
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            leave.get(10, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM team_memberships WHERE team_id=? AND user_id=?", Integer.class, f.team, departing)).isEqualTo(1);
        } finally { executor.shutdownNow(); }
    }

    @Test
    void assigneeChangeWaitingForLeaveRechecksCurrentMembership() throws Exception {
        Fixture f = fixture();
        long task = createTask(f);
        UUID departing = user();
        spaceMembers.save(new SpaceMembership(f.space, departing, SpaceMemberRole.USER));
        approveMember(f, departing);
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch assigning = new CountDownLatch(1);
        try {
            var assignment = new TransactionTemplate(transactions).execute(status -> {
                teamLeaves.leaveTeam(departing, f.team, null);
                var future = executor.submit(() -> {
                    assigning.countDown();
                    assertCode(() -> tasks.updateTask(f.member, task, new UpdateTaskRequest(0L, null, null, null, null, null, null,
                            List.of(new TaskAssigneeRequest(f.member, 50), new TaskAssigneeRequest(departing, 50)), null)), "INVALID_TASK_ASSIGNEES");
                });
                awaitLatch(assigning);
                assertThatThrownBy(() -> future.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            assignment.get(10, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM task_assignments WHERE task_id=? AND user_id=?", Integer.class, task, departing)).isZero();
            assertThat(tasks.getTask(f.member, task).task().version()).isZero();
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
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        Space space = spaces.createSpace(leader, "팀 계약", null, now.minusDays(1), now.plusDays(30));
        spaces.updateTeamBuildingPeriod(leader, space.getId(), now.minusHours(1), now.plusDays(1), 0L);
        spaceMembers.save(new SpaceMembership(space.getId(), member, SpaceMemberRole.USER));
        long team = teams.createTeam(leader, space.getId(), "팀").id();
        Fixture f = new Fixture(leader, member, space.getId(), team);
        approveMember(f, member);
        return f;
    }

    private void approveMember(Fixture f, UUID member) {
        long application = teams.apply(member, f.team).getId();
        teams.decideApplication(f.leader, application, TeamMembershipStatus.APPROVED);
    }

    private UUID user() {
        String subject = UUID.randomUUID().toString();
        return auth.login(new GoogleIdentity(subject, subject+"@example.com", "사용자")).id();
    }

    private long createTask(Fixture f) {
        return tasks.createTask(f.member, f.team, new CreateTaskRequest("작업", "설명", 3,
                (OffsetDateTime.now(ZoneOffset.UTC).plusDays(5)).minusDays(1),
                OffsetDateTime.now(ZoneOffset.UTC).plusDays(5), List.of(new TaskAssigneeRequest(f.member, 100)), f.leader)).id();
    }

    private TeamDeletionRequestResponse ready(Fixture f) {
        var request = teamDeletions.createDeletionRequest(f.leader, f.team).response();
        teamDeletions.updateDeletionConsent(f.leader, request.id(), true);
        return teamDeletions.updateDeletionConsent(f.member, request.id(), true);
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
