package com.fairplay.announcement;

import com.fairplay.announcement.dto.request.CreateAnnouncementRequest;
import com.fairplay.announcement.dto.request.UpdateAnnouncementRequest;
import com.fairplay.announcement.dto.response.AnnouncementResponse;
import com.fairplay.announcement.service.AnnouncementService;
import com.fairplay.announcement.service.AnnouncementAttachmentService;
import com.fairplay.auth.oauth.GoogleIdentity;
import com.fairplay.auth.service.AuthService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.service.SpaceService;
import com.fairplay.support.PostgresIntegrationTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.ai-review.enabled=false")
@AutoConfigureMockMvc
class AnnouncementAttachmentIntegrationTest extends PostgresIntegrationTest {
    private static final Path ROOT = temporaryRoot();
    @DynamicPropertySource static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.deliverables.storage-root", () -> ROOT.toString());
    }
    @Autowired AnnouncementService announcementService;
    @Autowired AnnouncementAttachmentService announcementAttachmentService;
    @Autowired FileCleanupService fileCleanupService;
    @Autowired AuthService authService;
    @Autowired SpaceService spaceService;
    @Autowired SpaceMembershipRepository spaceMembershipRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager platformTransactionManager;
    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;
    @MockitoSpyBean LocalFileStore localFileStore;
    UUID manager, member, outsider, otherManager;
    long spaceId, otherSpaceId;

    @BeforeEach void fixture() {
        manager=user("관리자"); member=user("회원"); outsider=user("비회원"); otherManager=user("다른 관리자");
        LocalDateTime now=LocalDateTime.now();
        spaceId=spaceService.createSpace(manager,"공지 공간",null,now.minusDays(1),now.plusDays(30)).getId();
        otherSpaceId=spaceService.createSpace(outsider,"다른 공간",null,now.minusDays(1),now.plusDays(30)).getId();
        spaceMembershipRepository.save(new SpaceMembership(spaceId,member,SpaceMemberRole.USER));
        spaceMembershipRepository.save(new SpaceMembership(spaceId,otherManager,SpaceMemberRole.MANAGER));
    }

    @Test @DisplayName("공지 목록은 정확한 전체 수와 첨부 요약을 같은 페이지 계약으로 반환한다")
    void listsCountAndAttachmentsWithoutDuplicatingAnnouncements() throws Exception {
        var first=create("일반",false); var pinned=create("고정",true); create("두 번째 일반",false);
        announcementAttachmentService.upload(manager,spaceId,pinned.id(),0L,file("한글.txt","첫 원본"));
        announcementAttachmentService.upload(manager,spaceId,pinned.id(),1L,file("두 번째.md","# 원본"));
        var page=announcementService.list(member,spaceId,0,1);
        assertThat(page.totalCount()).isEqualTo(3);
        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(pinned.id()); assertThat(item.attachments()).hasSize(2);
            assertThat(item.attachments()).extracting(attachment->attachment.id()).isSorted();
        });
        assertThat(announcementService.get(member,spaceId,first.id()).attachments()).isEmpty();
        var empty=announcementService.list(member,spaceId,Integer.MAX_VALUE,100);
        assertThat(empty.items()).isEmpty(); assertThat(empty.totalCount()).isEqualTo(3);
        mockMvc.perform(get(base()).param("page","3").param("size","1").with(as(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.totalCount").value(3));
        assertThat(announcementService.list(outsider,otherSpaceId,0,20).totalCount()).isZero();
    }

    @Test @DisplayName("첨부 추가·본문 수정·첨부 삭제는 부모 버전과 원본·나머지 첨부를 보존한다")
    void attachmentLifecycleUsesParentVersionAndPrivateDownload() throws Exception {
        var announcement=create("원문",false);
        var createdAt=announcementService.get(member,spaceId,announcement.id()).createdAt();
        var added=announcementAttachmentService.upload(manager,spaceId,announcement.id(),0L,file("개인 파일.txt","개인 원본"));
        long id=added.attachments().getFirst().id();
        assertThat(added.version()).isEqualTo(1); assertThat(added.createdAt()).isEqualTo(createdAt);
        mockMvc.perform(get(filePath(announcement.id(),id)).with(as(member)))
                .andExpect(status().isOk()).andExpect(content().bytes("개인 원본".getBytes(StandardCharsets.UTF_8)))
                .andExpect(header().string("X-Content-Type-Options","nosniff"))
                .andExpect(header().string("Cache-Control","private, no-store"))
                .andExpect(header().string("Content-Type","text/plain"));
        var edited=announcementService.update(otherManager,spaceId,announcement.id(),new UpdateAnnouncementRequest(1L,"새 제목","새 본문",false));
        assertThat(edited.attachments()).hasSize(1); assertThat(edited.version()).isEqualTo(2);
        announcementAttachmentService.upload(manager,spaceId,announcement.id(),2L,file("유지.txt","다른 원본"));
        announcementAttachmentService.delete(otherManager,spaceId,announcement.id(),id,3L);
        assertThat(announcementService.get(member,spaceId,announcement.id()).version()).isEqualTo(4);
        assertThat(announcementService.get(member,spaceId,announcement.id()).attachments()).hasSize(1);
        mockMvc.perform(get(filePath(announcement.id(),id)).with(as(member)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ANNOUNCEMENT_ATTACHMENT_NOT_FOUND"));
        assertThat(jdbcTemplate.queryForList("SELECT before_json::text || after_json::text FROM activity_logs WHERE target_type='ANNOUNCEMENT'",String.class))
                .noneMatch(value->value.contains("개인 파일")||value.contains("개인 원본")||value.contains("originals/"));
    }

    @Test @DisplayName("회원은 읽기만 가능하고 타 스페이스·타 공지 첨부와 권한 회수를 차단한다")
    void enforcesMembershipAndAttachmentParent() throws Exception {
        var announcement=create("공지",false); var another=create("다른 공지",false);
        long id=announcementAttachmentService.upload(manager,spaceId,announcement.id(),0L,file("자료.txt","원본")).attachments().getFirst().id();
        assertThatThrownBy(()->announcementAttachmentService.upload(member,spaceId,announcement.id(),1L,file("회원.txt","원본")))
                .isInstanceOf(ApiException.class).hasMessageContaining("권한");
        for(UUID user:List.of(member,outsider)) mockMvc.perform(delete(attachmentPath(announcement.id())+"/"+id)
                        .param("expectedVersion","1").with(as(user)).with(csrf().asHeader())).andExpect(status().isForbidden());
        mockMvc.perform(get(filePath(another.id(),id)).with(as(member))).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/spaces/"+otherSpaceId+"/announcements/"+announcement.id()+"/attachments/"+id+"/file").with(as(outsider)))
                .andExpect(status().isForbidden());
        jdbcTemplate.update("DELETE FROM space_memberships WHERE space_id=? AND user_id=?",spaceId,member);
        mockMvc.perform(get(filePath(announcement.id(),id)).with(as(member))).andExpect(status().isForbidden());
    }

    @ParameterizedTest @ValueSource(strings={"invalid.exe","invalid.hwp","invalid.png","../escape.txt","bad.pdf"})
    @DisplayName("허용하지 않는 첨부 형식·파일명·시그니처는 공지 전용 오류로 거절한다")
    void rejectsInvalidFiles(String name) throws Exception {
        long id=create("공지",false).id();
        mockMvc.perform(multipart(attachmentPath(id)).file(metadata(0)).file(file(name,"문서가 아님")).with(as(manager)).with(csrf().asHeader()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ANNOUNCEMENT_ATTACHMENT"));
        assertThat(announcementService.get(member,spaceId,id).version()).isZero();
    }

    @Test @DisplayName("빈 파일·크기 초과·중복 multipart와 인증·CSRF·metadata를 검증한다")
    void validatesMultipartSizeAndSecurity() throws Exception {
        long id=create("공지",false).id();
        mockMvc.perform(multipart(attachmentPath(id)).file(metadata(0)).file(file("빈.txt","")).with(as(manager)).with(csrf().asHeader()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart(attachmentPath(id)).file(metadata(0)).file(new MockMultipartFile("file","large.txt","text/plain",new byte[10485761]))
                        .with(as(manager)).with(csrf().asHeader())).andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"));
        mockMvc.perform(multipart(attachmentPath(id)).file(metadata(0)).file(metadata(0)).file(file("첨부.txt","원본")).with(as(manager)).with(csrf().asHeader()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart(attachmentPath(id)).file(metadata(0)).file(file("a.txt","a")).file(file("b.txt","b")).with(as(manager)).with(csrf().asHeader()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart(attachmentPath(id)).file(file("a.txt","a")).with(as(manager)).with(csrf().asHeader())).andExpect(status().isBadRequest());
        mockMvc.perform(multipart(attachmentPath(id)).file(metadata(0)).file(file("a.txt","a")).with(as(manager))).andExpect(status().isForbidden());
        mockMvc.perform(get(filePath(id,1L))).andExpect(status().isUnauthorized());
    }

    @Test @DisplayName("공지당10개 한도와 이전 버전 요청은 기존 첨부를 보존한다")
    void limitsAttachmentsAndRejectsStaleVersion() {
        long id=create("공지",false).id();
        for(long version=0;version<10;version++) announcementAttachmentService.upload(manager,spaceId,id,version,file("첨부.txt","원본"));
        assertThatThrownBy(()->announcementAttachmentService.upload(manager,spaceId,id,10L,file("초과.txt","원본")))
                .isInstanceOfSatisfying(ApiException.class,error->assertThat(error.getCode()).isEqualTo("ANNOUNCEMENT_ATTACHMENT_LIMIT_EXCEEDED"));
        assertThatThrownBy(()->announcementAttachmentService.upload(manager,spaceId,id,0L,file("충돌.txt","원본")))
                .isInstanceOfSatisfying(ApiException.class,error->assertThat(error.getCode()).isEqualTo("ANNOUNCEMENT_VERSION_CONFLICT"));
        assertThat(announcementService.get(member,spaceId,id).attachments()).hasSize(10);
    }

    @Test @DisplayName("감사 저장 실패는 첨부·버전을 롤백하고 새 준비 원본만 회수한다")
    void rollsBackAttachmentAndRecoversPreparedFile() {
        long id=create("공지",false).id();
        jdbcTemplate.execute("CREATE FUNCTION reject_attachment_audit() RETURNS trigger AS $$ BEGIN "
                + "IF NEW.action='ANNOUNCEMENT_ATTACHMENT_CREATED' THEN RAISE EXCEPTION 'test audit failure'; END IF; RETURN NEW; END; $$ LANGUAGE plpgsql");
        jdbcTemplate.execute("CREATE TRIGGER reject_attachment_audit BEFORE INSERT ON activity_logs FOR EACH ROW EXECUTE FUNCTION reject_attachment_audit()");
        try {
            assertThatThrownBy(()->announcementAttachmentService.upload(manager,spaceId,id,0L,file("실패.txt","실패 원본"))).isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("DROP TRIGGER reject_attachment_audit ON activity_logs");
            jdbcTemplate.execute("DROP FUNCTION reject_attachment_audit()");
        }
        var saved=announcementService.get(member,spaceId,id);
        assertThat(saved.version()).isZero(); assertThat(saved.attachments()).isEmpty();
        String key=jdbcTemplate.queryForObject("SELECT file_key FROM file_cleanup_jobs",String.class);
        assertThat(localFileStore.exists(key)).isTrue(); fileCleanupService.processDueFileCleanupJobs(); assertThat(localFileStore.exists(key)).isFalse();
    }

    @Test @DisplayName("공지/스페이스 삭제와 정리 큐는 원자적이며 DB 롤백 시 원본을 유지한다")
    void cascadesCleanupAndPreservesFilesOnRollback() {
        long id=create("공지",false).id();
        announcementAttachmentService.upload(manager,spaceId,id,0L,file("보존.txt","원본"));
        String key=key(id);
        new TransactionTemplate(platformTransactionManager).executeWithoutResult(status->{
            jdbcTemplate.update("DELETE FROM space_announcements WHERE id=?",id);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM file_cleanup_jobs",Long.class)).isEqualTo(1);
            status.setRollbackOnly();
        });
        assertThat(announcementService.get(member,spaceId,id).attachments()).hasSize(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM file_cleanup_jobs",Long.class)).isZero();
        jdbcTemplate.update("DELETE FROM spaces WHERE id=?",spaceId);
        assertThat(localFileStore.exists(key)).isTrue(); fileCleanupService.processDueFileCleanupJobs(); assertThat(localFileStore.exists(key)).isFalse();
    }

    @Test @DisplayName("살아 있는 공지 원본은 보호하고 삭제 실패는 영속 재시도한다")
    void protectsReferencesAndRetriesCleanup() {
        long id=create("공지",false).id();
        long attachmentId=announcementAttachmentService.upload(manager,spaceId,id,0L,file("원본.txt","원본")).attachments().getFirst().id();
        String key=key(id);
        jdbcTemplate.update("INSERT INTO file_cleanup_jobs(file_key,not_before) VALUES(?,?)",key,LocalDateTime.now().minusDays(1));
        fileCleanupService.processDueFileCleanupJobs(); assertThat(localFileStore.exists(key)).isTrue();
        announcementAttachmentService.delete(manager,spaceId,id,attachmentId,1L);
        doThrow(new IllegalStateException("디스크 실패")).doCallRealMethod().when(localFileStore).delete(key);
        fileCleanupService.processDueFileCleanupJobs();
        assertThat(jdbcTemplate.queryForObject("SELECT attempts FROM file_cleanup_jobs WHERE file_key=?",Integer.class,key)).isEqualTo(1);
        jdbcTemplate.update("UPDATE file_cleanup_jobs SET not_before=? WHERE file_key=?",LocalDateTime.now().minusDays(1),key);
        fileCleanupService.processDueFileCleanupJobs(); assertThat(localFileStore.exists(key)).isFalse();
    }

    @Test @DisplayName("동일 버전의 동시 업로드는 한 건만 성공한다")
    void serializesConcurrentUploads() throws Exception {
        long id=create("공지",false).id(); var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var results=List.of(executor.submit(()->uploadAfter(start,id)),executor.submit(()->uploadAfter(start,id)));
            start.countDown();
            assertThat(List.of(results.get(0).get(10,TimeUnit.SECONDS),results.get(1).get(10,TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("OK","ANNOUNCEMENT_VERSION_CONFLICT");
        }
        assertThat(announcementService.get(member,spaceId,id).attachments()).hasSize(1);
        assertThat(announcementService.get(member,spaceId,id).version()).isEqualTo(1);
    }

    @Test @DisplayName("저장 원본이 사라지면 공지 전용404를 반환한다")
    void reportsMissingOriginal() throws Exception {
        long id=create("공지",false).id();
        long attachmentId=announcementAttachmentService.upload(manager,spaceId,id,0L,file("원본.txt","원본")).attachments().getFirst().id();
        localFileStore.delete(key(id));
        mockMvc.perform(get(filePath(id,attachmentId)).with(as(member))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ANNOUNCEMENT_ATTACHMENT_FILE_NOT_FOUND"));
    }

    private String uploadAfter(CountDownLatch start,long id) throws Exception {
        start.await(5,TimeUnit.SECONDS);
        try { announcementAttachmentService.upload(manager,spaceId,id,0L,file("동시.txt","원본")); return "OK"; }
        catch(ApiException exception) { return exception.getCode(); }
    }

    @Test @DisplayName("공지 추가·삭제 경합에서도 전체 수와 페이지는 같은 읽기 시점이다")
    void countAndPageShareReadSnapshot() throws Exception {
        create("기준 공지",false); var start=new CountDownLatch(1);
        try(var executor=Executors.newSingleThreadExecutor()) {
            var writer=executor.submit(()->{
                start.await(5,TimeUnit.SECONDS);
                for(int iteration=0;iteration<80;iteration++) {
                    boolean present=iteration%2==0;
                    new TransactionTemplate(platformTransactionManager).executeWithoutResult(status->{
                        jdbcTemplate.update("DELETE FROM space_announcements WHERE id=999999");
                        if(present) jdbcTemplate.update("INSERT INTO space_announcements(id,space_id,author_id,title,content,pinned,created_at,updated_at) VALUES(999999,?,?,?, ?,false,?,?)",
                                spaceId,manager,"추가 공지","본문",LocalDateTime.now(),LocalDateTime.now());
                    });
                }
                return null;
            });
            start.countDown();
            for(int read=0;read<80;read++) {
                var page=announcementService.list(member,spaceId,0,100);
                assertThat(page.totalCount()).isIn(1L,2L);
                assertThat(page.items()).hasSize((int)page.totalCount());
            }
            writer.get(15,TimeUnit.SECONDS);
        }
    }
    private String key(long id) { return jdbcTemplate.queryForObject("SELECT file_key FROM announcement_attachments WHERE announcement_id=? ORDER BY id LIMIT 1",String.class,id); }
    private AnnouncementResponse create(String title,boolean pinned) {
        var request=jsonMapper.convertValue(Map.of("title",title,"content","본문","pinned",pinned),CreateAnnouncementRequest.class);
        return announcementService.create(manager,spaceId,request);
    }
    private MockMultipartFile file(String name,String text) { return new MockMultipartFile("file",name,"application/octet-stream",text.getBytes(StandardCharsets.UTF_8)); }
    private MockMultipartFile metadata(long version) { return new MockMultipartFile("metadata","","application/json",("{\"expectedVersion\":"+version+"}").getBytes(StandardCharsets.UTF_8)); }
    private String base() { return "/api/spaces/"+spaceId+"/announcements"; }
    private String attachmentPath(long id) { return base()+"/"+id+"/attachments"; }
    private String filePath(long id,long attachmentId) { return attachmentPath(id)+"/"+attachmentId+"/file"; }
    private UUID user(String name) { String subject=UUID.randomUUID().toString(); return authService.login(new GoogleIdentity(subject,subject+"@example.com",name)).id(); }
    private RequestPostProcessor as(UUID id) { return authentication(new UsernamePasswordAuthenticationToken(id.toString(),null,List.of())); }
    private static Path temporaryRoot() { try { return Files.createTempDirectory("fairplay-announcement-"); } catch(IOException exception) { throw new IllegalStateException(exception); } }
    @AfterAll static void removeFiles() throws IOException { try(var paths=Files.walk(ROOT)) { for(Path path:paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); } }
}
