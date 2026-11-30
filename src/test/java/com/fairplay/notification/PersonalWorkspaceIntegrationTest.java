package com.fairplay.notification;

import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.service.DeliverableCommandService;
import com.fairplay.task.dto.request.UpdateTaskContributionRequest;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.request.UpdateEvaluationRoundRequest;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.service.EvaluationRoundService;
import com.fairplay.evaluation.service.PeerEvaluationService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import com.fairplay.task.dto.request.CreateTaskRequest;
import com.fairplay.task.dto.request.TaskAssigneeRequest;
import com.fairplay.task.dto.request.UpdateTaskRequest;
import com.fairplay.task.dto.response.TaskResponse;
import com.fairplay.task.service.MyTaskService;
import com.fairplay.task.service.TaskCommandService;
import com.fairplay.task.service.TaskQueryService;
import com.fairplay.taskcomment.dto.request.CreateTaskCommentRequest;
import com.fairplay.taskcomment.dto.request.UpdateTaskCommentRequest;
import com.fairplay.taskcomment.service.TaskCommentService;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamDeletionService;
import com.fairplay.team.service.TeamLeaveService;
import com.fairplay.team.service.TeamApplicationService;
import com.fairplay.team.service.TeamService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class PersonalWorkspaceIntegrationTest extends PostgresIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-27T03:00:00Z");
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired TeamService teamService;
    @Autowired TeamApplicationService teamApplicationService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired TeamMembershipRepository teamMembershipRepository;
    @Autowired TaskCommandService taskCommandService;
    @Autowired TaskQueryService taskQueryService;
    @Autowired DeliverableCommandService deliverableCommandService;
    @Autowired MyTaskService myTaskService;
    @Autowired TaskCommentService taskCommentService;
    @Autowired NotificationService notificationService;
    @Autowired NotificationWorker notificationWorker;
    @Autowired NotificationOutboxDeliveryService notificationOutboxDeliveryService;
    @Autowired NotificationReminderService notificationReminderService;
    @Autowired EvaluationRoundService evaluationRoundService;
    @Autowired PeerEvaluationService peerEvaluationService;
    @Autowired TeamDeletionService teamDeletionService;
    @Autowired TeamLeaveService teamLeaveService;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @MockitoBean Clock clock;
    UUID manager, leader, member, colleague, outsider;
    long spaceId, teamId;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.ofHours(9));
        manager=user("관리자"); leader=user("리더"); member=user("팀원"); colleague=user("동료"); outsider=user("외부");
        spaceId=spaceService.createSpace(manager,"개인 업무 공간",null,now().minusDays(1),now().plusDays(30)).getId();
        spaceService.updateTeamBuildingPeriod(manager,spaceId,now().minusDays(1),now().plusDays(1),0L);
        for (UUID user : List.of(leader,member,colleague,outsider)) {
            spaceMembershipRepository.save(new SpaceMembership(spaceId,user,SpaceMemberRole.USER));
        }
        teamId=teamService.createTeam(leader,spaceId,"개인 업무 팀").id();
        for (UUID user : List.of(member,colleague)) {
            teamMembershipRepository.save(new TeamMembership(teamId,spaceId,user,TeamMembershipStatus.APPROVED,now()));
        }
    }

    @Test @DisplayName("전체 스페이스의 현재 본인 담당 미완료 세 상태만 마감순으로 조회한다")
    void aggregatesAssignedOpenWorkAcrossSpaces() throws Exception {
        var first=task("할 일",Map.of(member,100),now().plusDays(2));
        var second=task("진행",Map.of(member,50,colleague,50),now().minusHours(1));
        var third=task("수정",Map.of(member,100),now());
        jdbcTemplate.update("UPDATE tasks SET status='IN_PROGRESS' WHERE id=?",second.id());
        jdbcTemplate.update("UPDATE tasks SET status='REVISING' WHERE id=?",third.id());
        var done=task("완료",Map.of(member,100),now().minusDays(1));
        jdbcTemplate.update("UPDATE tasks SET status='DONE',completed_at=? WHERE id=?",now(),done.id());
        task("타인 담당",Map.of(colleague,100),now());
        long anotherSpace=spaceService.createSpace(manager,"두 번째 공간",null,now().minusDays(1),now().plusDays(30)).getId();
        spaceService.updateTeamBuildingPeriod(manager,anotherSpace,now().minusDays(1),now().plusDays(1),0L);
        spaceMembershipRepository.save(new SpaceMembership(anotherSpace,member,SpaceMemberRole.USER));
        spaceMembershipRepository.save(new SpaceMembership(anotherSpace,leader,SpaceMemberRole.USER));
        long anotherTeam=teamService.createTeam(member,anotherSpace,"다른 공간 팀").id();
        teamMembershipRepository.save(new TeamMembership(anotherTeam,anotherSpace,leader,TeamMembershipStatus.APPROVED,now()));
        var other=taskCommandService.createTask(member,anotherTeam,request("다른 공간",Map.of(member,100),now().plusDays(1)));
        var listed=myTaskService.list(member,0,20);
        assertThat(listed).extracting(item->item.taskId()).containsExactly(second.id(),third.id(),other.id(),first.id());
        assertThat(listed).extracting(item->item.isOverdue()).containsExactly(true,false,false,false);
        assertThat(myTaskService.list(manager,0,20)).isEmpty();
        assertThat(myTaskService.list(member,Integer.MAX_VALUE,100)).isEmpty();
        mockMvc.perform(get("/api/me/tasks").with(as(member)).param("userId",leader.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].myAllocationPercent").value(50))
                .andExpect(jsonPath("$[0].isOverdue").value(true))
                .andExpect(jsonPath("$[0].workRestrictionReasons").isArray())
                .andExpect(jsonPath("$[0].startAt").isString()).andExpect(jsonPath("$[0].description").doesNotExist());
        assertThat(myTaskService.list(member,1,2)).extracting(item->item.taskId()).containsExactly(other.id(),first.id());
    }

    @Test @DisplayName("완료·재수정·담당 제외·스페이스와 팀 소속 상실은 현재 할 일 범위에 반영한다")
    void refreshesCurrentScope() {
        var task=task("현재 담당",Map.of(member,100),now());
        jdbcTemplate.update("UPDATE tasks SET status='DONE',completed_at=? WHERE id=?",now(),task.id());
        assertThat(myTaskService.list(member,0,20)).isEmpty();
        jdbcTemplate.update("UPDATE tasks SET status='REVISING',completed_at=NULL WHERE id=?",task.id());
        assertThat(myTaskService.list(member,0,20)).hasSize(1);
        jdbcTemplate.update("DELETE FROM space_memberships WHERE user_id=? AND space_id=?",member,spaceId);
        assertThat(myTaskService.list(member,0,20)).isEmpty();
        spaceMembershipRepository.save(new SpaceMembership(spaceId,member,SpaceMemberRole.USER));
        jdbcTemplate.update("DELETE FROM team_memberships WHERE user_id=? AND team_id=?",member,teamId);
        assertThat(myTaskService.list(member,0,20)).isEmpty();
    }

    @Test @DisplayName("FINAL·삭제 동결·최소 인원 미달에도 미완료 작업을 표시하고 제한 사유를 구분한다")
    void readsFrozenWorkAndExplainsRestrictions() {
        task("동결 업무",Map.of(leader,100),now().minusHours(1));
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id<>?",teamId,leader);
        teamDeletionService.createDeletionRequest(leader,teamId);
        jdbcTemplate.update("INSERT INTO evaluation_rounds(space_id,type,status,opens_at,closes_at) VALUES(?,'FINAL','DRAFT',?,?)",
                spaceId,now().minusDays(2),now().minusDays(1));
        assertThat(myTaskService.list(leader,0,20).getFirst().workRestrictionReasons()).containsExactly(
                "TEAM_DELETION_IN_PROGRESS","TASK_WORK_CLOSED","INSUFFICIENT_TEAM_MEMBERS");
    }

    @Test @DisplayName("작업 배정·마감/배분 변경·제외 후 재배정은 수신자별 실제 변화만 알린다")
    void recordsTaskTransitionsWithoutSelfOrDuplicateNotifications() {
        var task=task("배정",Map.of(member,100),now().plusDays(1));
        notificationWorker.deliverPending(); notificationWorker.deliverPending();
        assertThat(list(member)).extracting(NotificationResponse::type).containsExactly(NotificationType.TASK_ASSIGNED);
        assertThat(list(leader)).isEmpty();
        var updated=taskCommandService.updateTask(leader,task.id(),update(Map.of("expectedVersion",0,"title","이름만 수정")));
        updated=taskCommandService.updateTask(leader,task.id(),update(Map.of("expectedVersion",updated.version(),"dueAt",task.dueAt().plusNanos(1))));
        notificationWorker.deliverPending();
        assertThat(list(member)).hasSize(1);
        updated=taskCommandService.updateTask(leader,task.id(),update(Map.of("expectedVersion",updated.version(),"dueAt",now().plusDays(2),
                "assignees",List.of(Map.of("userId",member,"allocationPercent",50),Map.of("userId",colleague,"allocationPercent",50)))));
        notificationWorker.deliverPending();
        assertThat(list(member)).extracting(NotificationResponse::type).containsExactly(NotificationType.TASK_UPDATED,NotificationType.TASK_ASSIGNED);
        assertThat(list(colleague)).extracting(NotificationResponse::type).containsExactly(NotificationType.TASK_ASSIGNED);
        updated=taskCommandService.updateTask(leader,task.id(),update(Map.of("expectedVersion",updated.version(),"assignees",
                List.of(Map.of("userId",colleague,"allocationPercent",100)))));
        notificationWorker.deliverPending();
        assertThat(list(member).getFirst().type()).isEqualTo(NotificationType.TASK_UNASSIGNED);
        taskCommandService.updateTask(leader,task.id(),update(Map.of("expectedVersion",updated.version(),"assignees",
                List.of(Map.of("userId",member,"allocationPercent",100)))));
        notificationWorker.deliverPending();
        assertThat(list(member).getFirst().type()).isEqualTo(NotificationType.TASK_ASSIGNED);
        assertThat(myTaskService.list(member,0,20)).hasSize(1);
    }

    @Test @DisplayName("담당자 한 명이 완료·재수정·재완료하면 다른 현재 담당자에게 사건별로 한 번 알린다")
    void notifiesOtherAssigneesOfCompletionAndRevision() {
        var task = readyJointTask();
        assertThat(list(member)).isEmpty();
        var completed = taskCommandService.updateTask(member, task.id(), update(Map.of("expectedVersion", task.version(), "status", "DONE")));
        notificationWorker.deliverPending();
        notificationWorker.deliverPending();

        assertThat(list(colleague)).hasSize(1);
        var notification = list(colleague).getFirst();
        assertThat(notification.type()).isEqualTo(NotificationType.TASK_COMPLETED);
        assertThat(notification.title()).isEqualTo("담당 작업이 완료되었습니다");
        assertThat(notification.message()).isEqualTo("공동 작업");
        assertThat(notification.target().type()).isEqualTo("TASK");
        assertThat(notification.target().id()).isEqualTo(task.id());
        assertThat(notification.target().taskId()).isNull();
        assertThat(notification.accessible()).isTrue();
        assertThat(list(member)).isEmpty();
        assertThat(list(leader)).isEmpty();
        assertThat(list(manager)).isEmpty();

        var revising = taskCommandService.updateTask(member, task.id(), update(Map.of("expectedVersion", completed.version(), "status", "REVISING")));
        notificationWorker.deliverPending();
        assertThat(list(colleague).getFirst().type()).isEqualTo(NotificationType.TASK_REVISING);
        var unchanged = taskCommandService.updateTask(member, task.id(), update(Map.of("expectedVersion", revising.version(), "status", "REVISING")));
        notificationWorker.deliverPending();
        assertThat(list(colleague)).hasSize(2);
        taskCommandService.updateTask(colleague, task.id(), update(Map.of("expectedVersion", unchanged.version(), "status", "DONE")));
        notificationWorker.deliverPending();
        assertThat(list(member)).extracting(NotificationResponse::type).containsExactly(NotificationType.TASK_COMPLETED);
        assertThat(list(colleague)).hasSize(2);
    }

    @Test @DisplayName("실패하거나 롤백한 완료 요청은 작업 상태와 완료 알림을 함께 보존한다")
    void doesNotNotifyFailedOrRolledBackCompletion() {
        var task = task("미완료", Map.of(member, 50, colleague, 50), now().plusDays(1));
        var progress = taskCommandService.updateTask(member, task.id(), update(Map.of("expectedVersion", task.version(), "status", "IN_PROGRESS")));
        notificationWorker.deliverPending();
        jdbcTemplate.update("DELETE FROM personal_notifications");
        assertCode(() -> taskCommandService.updateTask(member, progress.id(), update(Map.of("expectedVersion", progress.version(), "status", "DONE"))),
                "CONTRIBUTION_DESCRIPTION_REQUIRED");
        notificationWorker.deliverPending();
        assertThat(list(colleague)).isEmpty();

        var ready = readyJointTask();
        new TransactionTemplate(platformTransactionManager).executeWithoutResult(transaction -> {
            taskCommandService.updateTask(member, ready.id(), update(Map.of("expectedVersion", ready.version(), "status", "DONE")));
            transaction.setRollbackOnly();
        });
        notificationWorker.deliverPending();
        assertThat(taskQueryService.getTask(member, ready.id()).task().status().name()).isEqualTo("IN_PROGRESS");
        assertThat(taskQueryService.getTask(member, ready.id()).task().version()).isEqualTo(ready.version());
        assertThat(list(colleague)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM personal_notification_outbox WHERE type IN ('TASK_COMPLETED','TASK_REVISING')", Long.class)).isZero();
    }

    @Test @DisplayName("완료 알림은 전달·조회 시 접근 권한을 확인하고 삭제 작업의 제목을 숨긴다")
    void protectsCompletedTaskNotificationsAfterAccessChanges() {
        var task = readyJointTask();
        taskCommandService.updateTask(member, task.id(), update(Map.of("expectedVersion", task.version(), "status", "DONE")));
        notificationWorker.deliverPending();
        assertThat(notificationService.unreadCount(colleague)).isEqualTo(1);
        teamLeaveService.leaveTeam(colleague, teamId, null, null);
        assertThat(list(colleague)).hasSize(1).allSatisfy(item -> {
            assertThat(item.accessible()).isFalse();
            assertThat(item.message()).isNull();
            assertThat(item.target()).isNull();
        });
        assertThat(notificationService.unreadCount(colleague)).isZero();
        var current = taskQueryService.getTask(member, task.id()).task();
        var revising = taskCommandService.updateTask(member, task.id(), update(Map.of("expectedVersion", current.version(), "status", "REVISING",
                "assignees", List.of(Map.of("userId", member, "allocationPercent", 100)))));
        notificationWorker.deliverPending();
        assertThat(list(colleague)).hasSize(1);
        taskCommandService.deleteTask(leader, task.id(), revising.version());
        assertThat(list(colleague).getFirst().accessible()).isFalse();
    }

    private TaskResponse readyJointTask() {
        var task = task("공동 작업", Map.of(member, 50, colleague, 50), now().plusDays(1));
        var progress = taskCommandService.updateTask(member, task.id(), update(Map.of("expectedVersion", task.version(), "status", "IN_PROGRESS")));
        for (UUID assignee : List.of(member, colleague)) {
            var description = jsonMapper.readValue(jsonMapper.writeValueAsString(Map.of("expectedVersion", progress.version(),
                    "contributionDescription", "담당 범위의 결과를 작성하고 확인했습니다.")), UpdateTaskContributionRequest.class);
            taskCommandService.updateContribution(assignee, task.id(), description);
            progress = taskQueryService.getTask(member, task.id()).task();
        }
        deliverableCommandService.createTextDeliverable(member, teamId, new CreateDeliverableRequest(task.id(), "작업 결과", null, "완료한 공동 작업의 산출물"));
        notificationWorker.deliverPending();
        jdbcTemplate.update("DELETE FROM personal_notifications");
        return taskQueryService.getTask(member, task.id()).task();
    }

    @Test @DisplayName("댓글 최초 작성만 담당자에게 알리고 수정·자기 댓글에는 새 알림을 만들지 않는다")
    void commentsRespectParticipantsAndDeletion() {
        var task=task("댓글 업무",Map.of(member,100),now());
        notificationWorker.deliverPending();
        var comment=taskCommentService.create(leader,task.id(),new CreateTaskCommentRequest("댓글 원문은 알림에 복제하지 않음"));
        taskCommentService.update(leader,comment.id(),new UpdateTaskCommentRequest("수정된 비공개 댓글 원문"));
        taskCommentService.create(member,task.id(),new CreateTaskCommentRequest("본인 댓글"));
        notificationWorker.deliverPending();
        var notification=list(member).getFirst();
        assertThat(notification.type()).isEqualTo(NotificationType.TASK_COMMENT_CREATED);
        assertThat(notification.message()).isEqualTo("댓글 업무");
        assertThat(notification.target().id()).isEqualTo(comment.id());
        assertThat(notification.target().taskId()).isEqualTo(task.id());
        assertThat(list(member)).hasSize(2);
        taskCommentService.delete(leader,comment.id());
        assertThat(list(member).getFirst().accessible()).isFalse();
        assertThat(notificationService.unreadCount(member)).isEqualTo(1);
        var pending=taskCommentService.create(leader,task.id(),new CreateTaskCommentRequest("전달 전에 삭제"));
        taskCommentService.delete(leader,pending.id());
        notificationWorker.deliverPending();
        assertThat(list(member)).hasSize(2);
    }

    @Test @DisplayName("권한 회수와 원본 삭제는 목록 원문을 가리고 헤더와 안 읽은 수에서 제외한다")
    void redactsRevokedAndDeletedSourcesBeforePagination() throws Exception {
        var task=task("보호된 제목",Map.of(member,100),now());
        notificationWorker.deliverPending();
        var original=list(member).getFirst();
        jdbcTemplate.update("DELETE FROM team_memberships WHERE team_id=? AND user_id=?",teamId,member);
        var redacted=list(member).getFirst();
        assertThat(redacted.id()).isEqualTo(original.id());
        assertThat(redacted.createdAt()).isEqualTo(original.createdAt());
        assertThat(redacted.readAt()).isEqualTo(original.readAt());
        assertThat(redacted.accessible()).isFalse();
        assertThat(redacted.title()).isEqualTo("더 이상 접근할 수 없는 항목입니다");
        assertThat(redacted.type()).isNull(); assertThat(redacted.target()).isNull();
        assertThat(redacted.message()).isNull(); assertThat(redacted.teamId()).isNull(); assertThat(redacted.spaceId()).isNull();
        assertThat(notificationService.unreadCount(member)).isZero();
        assertThat(notificationService.list(member,NotificationFilter.ALL,true,5,null).items()).isEmpty();
        var hidden=jsonMapper.readTree(mockMvc.perform(get("/api/me/notifications").with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].message").isEmpty())
                .andReturn().getResponse().getContentAsString()).get("items").get(0);
        assertThat(hidden.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                "id","type","title","message","spaceId","teamId","target","accessible","createdAt","readAt");
        for (String field : List.of("type","message","spaceId","teamId","target")) assertThat(hidden.get(field).isNull()).isTrue();
        notificationService.read(member,redacted.id());
        assertThat(list(member).getFirst().readAt()).isNotNull();
        teamMembershipRepository.save(new TeamMembership(teamId,spaceId,member,TeamMembershipStatus.APPROVED,now()));
        taskCommandService.deleteTask(leader,task.id(),0L);
        assertThat(list(member).getFirst().accessible()).isFalse();
    }

    @Test @DisplayName("커서 정렬·현재 권한 필터·사용자 결합과 큰 카운트를 일관되게 제공한다")
    void paginatesAndBindsCursorToEffectiveFilterAndUser() {
        for (int index=0;index<7;index++) task("작업"+index,Map.of(member,100),now());
        notificationWorker.deliverPending();
        var first=notificationService.list(member,NotificationFilter.ALL,false,2,null);
        assertThat(first.items()).hasSize(2); assertThat(first.nextCursor()).isNotNull();
        var next=notificationService.list(member,NotificationFilter.ALL,false,5,first.nextCursor());
        assertThat(next.items()).hasSize(5); assertThat(next.nextCursor()).isNull();
        assertThat(next.items()).extracting(NotificationResponse::id).doesNotContain(first.items().getFirst().id());
        assertCode(()->notificationService.list(outsider,NotificationFilter.ALL,false,2,first.nextCursor()),"INVALID_REQUEST");
        assertCode(()->notificationService.list(member,NotificationFilter.UNREAD,false,2,first.nextCursor()),"INVALID_REQUEST");
        assertCode(()->notificationService.list(member,NotificationFilter.ALL,false,2,first.nextCursor()+"broken"),"INVALID_REQUEST");
        var unread=notificationService.list(member,NotificationFilter.UNREAD,false,2,null);
        assertThat(notificationService.list(member,NotificationFilter.UNREAD,true,5,unread.nextCursor()).items()).hasSize(5);
        assertThat(notificationService.unreadCount(member)).isEqualTo(7);
        long target=list(member).getFirst().target().id();
        taskCommandService.deleteTask(leader,target,0L);
        assertThat(notificationService.list(member,NotificationFilter.ALL,true,5,null).items()).hasSize(5);
        assertThat(notificationService.unreadCount(member)).isEqualTo(6);
    }

    @Test @DisplayName("읽음 API는 본인 소유권·CSRF·최초 시각을 지키고 모두 읽음 반복에도 멱등이다")
    void readApiContract() throws Exception {
        task("읽음",Map.of(member,100),now()); notificationWorker.deliverPending();
        long id=list(member).getFirst().id();
        mockMvc.perform(get("/api/me/tasks")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/me/notifications")).andExpect(status().isUnauthorized());
        mockMvc.perform(patch("/api/me/notifications/"+id+"/read").with(as(member))).andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/me/notifications/"+id+"/read").with(as(outsider)).with(csrf()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        mockMvc.perform(patch("/api/me/notifications/"+id+"/read").with(as(member)).with(csrf()))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        var readAt=list(member).getFirst().readAt();
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        notificationService.read(member,id); notificationService.readAll(member); notificationService.readAll(member);
        assertThat(list(member).getFirst().readAt()).isEqualTo(readAt);
        assertThat(myTaskService.list(member,0,20)).hasSize(1);
        mockMvc.perform(get("/api/me/notifications/unread-count").with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(0));
        mockMvc.perform(post("/api/me/notifications/read-all").with(as(member)).with(csrf()))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        mockMvc.perform(get("/api/me/tasks").with(as(member)).param("page","-1")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/me/notifications").with(as(member)).param("size","101")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/me/notifications").with(as(member)).param("accessibleOnly","1")).andExpect(status().isBadRequest());
    }

    @Test @DisplayName("같은 알림 사건을 여러 전달자가 동시에 처리해도 수신자당 한 건만 저장한다")
    void concurrentDeliveryIsIdempotent() throws Exception {
        task("동시 전달",Map.of(member,100),now());
        var candidate=notificationOutboxDeliveryService.pending().getFirst();
        try (var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(()->notificationOutboxDeliveryService.deliver(candidate));
            var second=executor.submit(()->notificationOutboxDeliveryService.deliver(candidate));
            first.get(10,TimeUnit.SECONDS); second.get(10,TimeUnit.SECONDS);
        }
        notificationOutboxDeliveryService.deliver(candidate);
        assertThat(list(member)).hasSize(1);
    }

    @Test @DisplayName("전달 전 작업 삭제와 전원 동의 팀 삭제는 예약 전달을 취소하고 과거 알림의 원문을 가린다")
    void cancelsPendingDeliveryOnTaskAndTeamDeletion() {
        var deleted=task("삭제할 작업",Map.of(member,100),now());
        taskCommandService.deleteTask(leader,deleted.id(),0L);
        notificationWorker.deliverPending(); assertThat(list(member)).isEmpty();
        task("이미 전달한 작업",Map.of(member,100),now()); notificationWorker.deliverPending();
        task("아직 전달하지 않은 작업",Map.of(member,100),now());
        var request=teamDeletionService.createDeletionRequest(leader,teamId).response();
        for (UUID user : List.of(leader,member,colleague)) teamDeletionService.updateDeletionConsent(user,request.id(),true);
        var ready=teamDeletionService.getDeletionRequest(leader,teamId);
        teamDeletionService.deleteTeam(leader,teamId,ready.id(),ready.version());
        notificationWorker.deliverPending();
        assertThat(list(member)).hasSize(1).allSatisfy(item->assertThat(item.accessible()).isFalse());
        assertThat(notificationService.unreadCount(member)).isZero();
        assertThat(myTaskService.list(member,0,20)).isEmpty();
    }

    @Test @DisplayName("업무 롤백은 작업과 알림 생성 요청을 함께 취소한다")
    void rollsBackBusinessAndNotificationTogether() {
        new TransactionTemplate(platformTransactionManager).execute(status->{
            task("롤백",Map.of(member,100),now()); status.setRollbackOnly(); return null;
        });
        notificationWorker.deliverPending();
        assertThat(myTaskService.list(member,0,20)).isEmpty();
        assertThat(list(member)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM personal_notification_outbox",Long.class)).isZero();
    }

    @Test @DisplayName("알림 저장 장애 후 재시도와 워커 반복은 업무를 유지하고 한 번만 전달한다")
    void retriesDurablyAfterDeliveryFailure() {
        task("재시도",Map.of(member,100),now());
        jdbcTemplate.execute("CREATE FUNCTION reject_notification_149() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'delivery unavailable'; END $$");
        jdbcTemplate.execute("CREATE TRIGGER reject_notification_149 BEFORE INSERT ON personal_notifications FOR EACH ROW EXECUTE FUNCTION reject_notification_149()");
        try { notificationWorker.deliverPending(); } finally {
            jdbcTemplate.execute("DROP TRIGGER reject_notification_149 ON personal_notifications");
            jdbcTemplate.execute("DROP FUNCTION reject_notification_149()");
        }
        assertThat(myTaskService.list(member,0,20)).hasSize(1); assertThat(list(member)).isEmpty();
        when(clock.instant()).thenReturn(NOW.plusSeconds(31));
        notificationWorker.deliverPending(); notificationWorker.deliverPending();
        assertThat(list(member)).hasSize(1);
    }

    @Test @DisplayName("가입 반려·동일 행 재신청 후 승인은 별도 사건이며 신청자는 팀 소속 없이도 결과를 본다")
    void notifiesApplicationDecisionsWithoutApprovedMembershipRequirement() {
        var application=teamApplicationService.apply(outsider,teamId);
        teamApplicationService.decideApplication(leader,application.getId(),TeamMembershipStatus.REJECTED);
        notificationWorker.deliverPending();
        assertThat(list(outsider).getFirst().type()).isEqualTo(NotificationType.TEAM_APPLICATION_REJECTED);
        assertThat(list(outsider).getFirst().accessible()).isTrue();
        var repeated=teamApplicationService.apply(outsider,teamId);
        assertThat(repeated.getId()).isEqualTo(application.getId());
        teamApplicationService.decideApplication(leader,repeated.getId(),TeamMembershipStatus.APPROVED);
        notificationWorker.deliverPending();
        assertThat(list(outsider)).extracting(NotificationResponse::type).containsExactly(
                NotificationType.TEAM_APPLICATION_APPROVED,NotificationType.TEAM_APPLICATION_REJECTED);
    }

    @Test @DisplayName("예정 시각만 지난 DRAFT에는 알림이 없고 실제 OPEN과 일정별 마감 임박만 발송한다")
    void schedulesOnlyActualOpenRoundsAndChangedDeadlines() {
        long roundId=createMid();
        notificationWorker.enqueueReminders(); notificationWorker.deliverPending(); assertThat(list(member)).isEmpty();
        var opened=processSchedulesAndGetRound(manager,roundId);
        notificationWorker.deliverPending(); notificationWorker.enqueueReminders(); notificationWorker.deliverPending();
        assertThat(list(member)).extracting(NotificationResponse::type).containsExactly(
                NotificationType.EVALUATION_DEADLINE_APPROACHING,NotificationType.EVALUATION_ROUND_OPENED);
        notificationWorker.enqueueReminders(); notificationWorker.deliverPending(); assertThat(list(member)).hasSize(2);
        var unchanged=evaluationRoundService.update(manager,roundId,new UpdateEvaluationRoundRequest(null,opened.closesAt(),opened.version()));
        notificationWorker.enqueueReminders(); notificationWorker.deliverPending(); assertThat(list(member)).hasSize(2);
        unchanged=evaluationRoundService.update(manager,roundId,new UpdateEvaluationRoundRequest(null,opened.closesAt().plusNanos(1),unchanged.version()));
        notificationWorker.enqueueReminders(); notificationWorker.deliverPending(); assertThat(list(member)).hasSize(2);
        var extended=evaluationRoundService.update(manager,roundId,new UpdateEvaluationRoundRequest(null,now().plusDays(2),unchanged.version()));
        notificationWorker.enqueueReminders(); notificationWorker.deliverPending(); assertThat(list(member)).hasSize(2);
        evaluationRoundService.update(manager,roundId,new UpdateEvaluationRoundRequest(null,now().plusHours(3),extended.version()));
        notificationWorker.enqueueReminders(); notificationWorker.deliverPending(); assertThat(list(member)).hasSize(3);
        Instant closingInstant=clock.instant().plusSeconds(3*3600);
        when(clock.instant()).thenReturn(closingInstant);
        notificationWorker.enqueueReminders(); notificationWorker.deliverPending(); assertThat(list(member)).hasSize(3);
    }

    @Test @DisplayName("최종 제출이 먼저 커밋되면 해당 사용자의 미전달 마감 임박 알림을 취소한다")
    void rechecksSubmissionBeforeReminderDelivery() {
        long roundId=createMid(); processSchedulesAndGetRound(manager,roundId); notificationWorker.deliverPending();
        notificationWorker.enqueueReminders();
        for (UUID target : List.of(leader,colleague)) {
            peerEvaluationService.saveResponse(member,roundId,target,new SavePeerResponseRequest(new PeerScores(3,3,3,3),null));
        }
        peerEvaluationService.submit(member,roundId);
        notificationWorker.deliverPending();
        assertThat(list(member)).extracting(NotificationResponse::type).containsExactly(NotificationType.EVALUATION_ROUND_OPENED);
        assertThat(list(leader)).extracting(NotificationResponse::type).containsExactly(
                NotificationType.EVALUATION_DEADLINE_APPROACHING,NotificationType.EVALUATION_ROUND_OPENED);
    }

    @Test @DisplayName("마감 일정 변경은 이전 예약을 취소하고 복구 시 새 일정의24시간 경계에서 한 번 알린다")
    void reschedulesAndRecoversAtTwentyFourHourBoundary() {
        long roundId=createMid(); var opened=processSchedulesAndGetRound(manager,roundId); notificationWorker.deliverPending();
        notificationWorker.enqueueReminders();
        evaluationRoundService.update(manager,roundId,new UpdateEvaluationRoundRequest(null,now().plusHours(26),opened.version()));
        notificationWorker.deliverPending(); assertThat(list(member)).hasSize(1);
        notificationWorker.enqueueReminders(); notificationWorker.deliverPending(); assertThat(list(member)).hasSize(1);
        Instant boundary=clock.instant().plusSeconds(2*3600);
        when(clock.instant()).thenReturn(boundary);
        notificationWorker.enqueueReminders(); notificationWorker.deliverPending(); notificationWorker.enqueueReminders(); notificationWorker.deliverPending();
        assertThat(list(member)).hasSize(2);
        assertThat(list(member).getFirst().type()).isEqualTo(NotificationType.EVALUATION_DEADLINE_APPROACHING);
    }

    @Test @DisplayName("모두 읽음 스냅샷 이후 늦게 커밋된 이전 ID 알림도 미읽음으로 유지한다")
    void bulkReadExcludesLateCommitsEvenWithEarlierIdentity() throws Exception {
        var task=task("동시 읽음",Map.of(member,100),now()); notificationWorker.deliverPending();
        long lockedId=list(member).getFirst().id();
        var inserted=new CountDownLatch(1); var commitNew=new CountDownLatch(1);
        var locked=new CountDownLatch(1); var releaseLock=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(3)) {
            var late=executor.submit(()->new TransactionTemplate(platformTransactionManager).execute(status->{
                long id=jdbcTemplate.queryForObject("""
                        INSERT INTO personal_notifications(recipient_id,type,space_id,team_id,target_id,task_id,dedup_key,created_at)
                        VALUES(?,'TASK_ASSIGNED',?,?,?,?,?,?) RETURNING id
                        """,Long.class,member,spaceId,teamId,task.id(),task.id(),UUID.randomUUID().toString(),now());
                inserted.countDown(); await(commitNew); return id;
            }));
            await(inserted);
            task("먼저 보이는 높은 ID",Map.of(member,100),now()); notificationWorker.deliverPending();
            var blocker=executor.submit(()->new TransactionTemplate(platformTransactionManager).execute(status->{
                jdbcTemplate.queryForList("SELECT id FROM personal_notifications WHERE id=? FOR UPDATE",Long.class,lockedId);
                locked.countDown(); await(releaseLock); return null;
            }));
            await(locked);
            var bulk=executor.submit(()->notificationService.readAll(member));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
            boolean waiting=false;
            while (!waiting && System.nanoTime()<deadline) {
                waiting=Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                        SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE pid<>pg_backend_pid()
                            AND datname=current_database() AND wait_event_type='Lock' AND query LIKE '%WITH eligible AS MATERIALIZED%')
                        """,Boolean.class));
                if (!waiting) Thread.sleep(20);
            }
            try {
                assertThat(waiting).isTrue();
                commitNew.countDown(); long lateId=late.get(10,TimeUnit.SECONDS);
                releaseLock.countDown(); blocker.get(10,TimeUnit.SECONDS); bulk.get(10,TimeUnit.SECONDS);
                assertThat(list(member)).filteredOn(item->item.id()==lateId).singleElement().satisfies(item->assertThat(item.readAt()).isNull());
                assertThat(notificationService.unreadCount(member)).isEqualTo(1);
            } finally { commitNew.countDown(); releaseLock.countDown(); }
        }
    }

    private long createMid() {
        when(clock.instant()).thenReturn(NOW.plusSeconds(2*24*3600));
        return evaluationRoundService.create(manager,spaceId,new CreateEvaluationRoundRequest(EvaluationRoundType.MID,
                now().minusSeconds(1),now().plusHours(2))).id();
    }

    private UUID user(String name) {
        String subject=UUID.randomUUID().toString();
        return authService.login(new GoogleIdentity(subject,subject+"@example.com",name)).id();
    }
    private TaskResponse task(String title,Map<UUID,Integer> assignments,LocalDateTime dueAt) {
        return taskCommandService.createTask(leader,teamId,request(title,assignments,dueAt));
    }
    private CreateTaskRequest request(String title,Map<UUID,Integer> assignments,LocalDateTime dueAt) {
        return new CreateTaskRequest(title,"업무 계약 검증",90,dueAt.minusDays(1),dueAt,
                assignments.entrySet().stream().map(entry->new TaskAssigneeRequest(entry.getKey(),entry.getValue())).toList());
    }
    private UpdateTaskRequest update(Map<String,Object> fields) { return jsonMapper.readValue(jsonMapper.writeValueAsString(fields),UpdateTaskRequest.class); }
    private List<NotificationResponse> list(UUID user) { return notificationService.list(user,NotificationFilter.ALL,false,100,null).items(); }
    private LocalDateTime now() { return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.ofHours(9)); }
    private RequestPostProcessor as(UUID user) { return authentication(UsernamePasswordAuthenticationToken.authenticated(user.toString(),null,List.of())); }
    private void assertCode(Runnable action,String code) {
        assertThatThrownBy(action::run).isInstanceOf(ApiException.class).extracting("code").isEqualTo(code);
    }
    private void await(CountDownLatch latch) {
        try { if (!latch.await(10,TimeUnit.SECONDS)) throw new AssertionError("경합 검증 시간 초과"); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new AssertionError(exception); }
    }
}
