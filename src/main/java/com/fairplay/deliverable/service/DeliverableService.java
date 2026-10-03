package com.fairplay.deliverable.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.deliverable.storage.FilePreparationService;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.deliverable.storage.PreparedFile;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import java.io.InputStream;
import java.net.URI;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class DeliverableService {
    public static final long TEAM_MAX_BYTES = 1073741824L;
    private final DeliverableRepository deliverables;
    private final TaskRepository tasks;
    private final TeamRepository teams;
    private final TaskAssignmentRepository assignments;
    private final MembershipAccess access;
    private final SpaceMembershipRepository spaceMembers;
    private final FilePreparationService preparation;
    private final FileCleanupService cleanup;
    private final LocalFileStore files;
    private final Clock clock;
    private final TransactionTemplate tx;

    public DeliverableService(DeliverableRepository deliverables, TaskRepository tasks, TeamRepository teams,
            TaskAssignmentRepository assignments, MembershipAccess access, SpaceMembershipRepository spaceMembers,
            FilePreparationService preparation, FileCleanupService cleanup, LocalFileStore files, Clock clock,
            PlatformTransactionManager transactions) {
        this.deliverables = deliverables; this.tasks = tasks; this.teams = teams; this.assignments = assignments;
        this.access = access; this.spaceMembers = spaceMembers; this.preparation = preparation; this.cleanup = cleanup;
        this.files = files; this.clock = clock; this.tx = new TransactionTemplate(transactions);
    }

    @Transactional(readOnly = true)
    public List<DeliverableResponse> list(UUID user, Long teamId, Long taskId, int page, int size) {
        Team team = team(teamId); requireReader(user, team);
        if (taskId != null) requireSameTeam(tasks.findById(taskId).orElseThrow(TaskException::notFound), teamId);
        var result = taskId == null ? deliverables.findByTeamIdOrderByCreatedAtDescIdDesc(teamId, PageRequest.of(page, size))
                : deliverables.findByTeamIdAndTaskIdOrderByCreatedAtDescIdDesc(teamId, taskId, PageRequest.of(page, size));
        return result.stream().map(DeliverableResponse::from).toList();
    }

    public DeliverableResponse create(UUID user, Long teamId, CreateDeliverableRequest request) {
        if (request.type() == DeliverableType.FILE) throw DeliverableException.invalidRequest();
        validateText(request.type(), request.textOrUrl());
        return tx.execute(status -> {
            Task task = lockTask(request.taskId(), teamId);
            team(teamId); access.requireApprovedTeamMember(teamId, user);
            if (task != null) requireTaskWriter(task, user);
            Deliverable d = deliverables.saveAndFlush(new Deliverable(teamId, request.taskId(), user, request.title(),
                    request.description(), request.category(), request.type(), request.textOrUrl(), null, now()));
            touch(task, true);
            return DeliverableResponse.from(d);
        });
    }

    public DeliverableResponse upload(UUID user, Long teamId, UploadDeliverableRequest request, MultipartFile file) {
        // 검사/준비 저장 전에 기본 권한을 확인하고 DB 잠금 이후에도 다시 검사한다.
        team(teamId); access.requireApprovedTeamMember(teamId, user);
        PreparedFile prepared = preparation.prepare(file);
        try {
            return tx.execute(status -> {
                Task task = lockTask(request.taskId(), teamId);
                teams.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
                access.requireApprovedTeamMember(teamId, user);
                if (task != null) requireTaskWriter(task, user);
                requireCapacity(teamId, 0L, prepared.sizeBytes());
                cleanup.adopt(prepared.key());
                Deliverable d = deliverables.saveAndFlush(new Deliverable(teamId, request.taskId(), user,
                        request.title(), request.description(), request.category(), DeliverableType.FILE, null, prepared, now()));
                touch(task, true);
                return DeliverableResponse.from(d);
            });
        } catch (RuntimeException exception) { cleanup.discard(prepared.key()); throw exception; }
    }

    public DeliverableResponse update(UUID user, Long id, UpdateDeliverableRequest request, MultipartFile file) {
        if (!request.hasChanges() && file == null) throw DeliverableException.invalidRequest();
        PreparedFile prepared = null;
        if (file != null) {
            var location = deliverables.location(id).orElseThrow(DeliverableException::notFound);
            access.requireApprovedTeamMember(location.getTeamId(), user);
            if (location.getType() != DeliverableType.FILE || request.getTextOrUrl() != null) throw DeliverableException.invalidRequest();
            prepared = preparation.prepare(file);
        }
        PreparedFile replacement = prepared;
        try {
            return tx.execute(status -> {
                var location = deliverables.location(id).orElseThrow(DeliverableException::notFound);
                Task task = lockTask(location.getTaskId(), location.getTeamId());
                if (replacement != null) teams.findByIdForUpdate(location.getTeamId()).orElseThrow(TeamException::teamNotFound);
                Deliverable d = deliverables.findByIdForUpdate(id).orElseThrow(DeliverableException::notFound);
                requireWriter(user, d, task, request, replacement != null, false);
                requireVersion(d, request.getExpectedVersion());
                String title = request.getTitle() == null ? d.getTitle() : request.getTitle();
                String description = request.isDescriptionPresent() ? request.getDescription() : d.getDescription();
                var category = request.getCategory() == null ? d.getCategory() : request.getCategory();
                String text = request.getTextOrUrl() == null ? d.getTextOrUrl() : request.getTextOrUrl();
                if (d.getType() == DeliverableType.FILE) {
                    if (request.getTextOrUrl() != null) throw DeliverableException.invalidRequest();
                } else { if (replacement != null) throw DeliverableException.invalidRequest(); validateText(d.getType(), text); }
                if (replacement != null) {
                    requireCapacity(d.getTeamId(), d.getSizeBytes(), replacement.sizeBytes());
                    cleanup.adopt(replacement.key());
                    cleanup.enqueue(d.getFileKey());
                }
                boolean changed = d.revise(title, description, category, text, replacement, now());
                deliverables.flush();
                touch(task, changed);
                return DeliverableResponse.from(d);
            });
        } catch (RuntimeException exception) {
            if (replacement != null) cleanup.discard(replacement.key());
            throw exception;
        }
    }

    public void delete(UUID user, Long id, Long expectedVersion) {
        tx.executeWithoutResult(status -> {
            var location = deliverables.location(id).orElseThrow(DeliverableException::notFound);
            Task task = lockTask(location.getTaskId(), location.getTeamId());
            if (location.getType() == DeliverableType.FILE) teams.findByIdForUpdate(location.getTeamId()).orElseThrow(TeamException::teamNotFound);
            Deliverable d = deliverables.findByIdForUpdate(id).orElseThrow(DeliverableException::notFound);
            requireWriter(user, d, task, null, false, true);
            requireVersion(d, expectedVersion);
            cleanup.enqueue(d.getFileKey());
            deliverables.delete(d); deliverables.flush();
            touch(task, true);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteForTask(Task task) {
        if (deliverables.existsByTaskIdAndType(task.getId(), DeliverableType.FILE)) {
            teams.findByIdForUpdate(task.getTeamId()).orElseThrow(TeamException::teamNotFound);
        }
        List<Deliverable> linked = deliverables.findByTaskIdForUpdate(task.getId());
        for (Deliverable d : linked) cleanup.enqueue(d.getFileKey());
        deliverables.deleteAll(linked); deliverables.flush();
    }

    @Transactional(readOnly = true)
    public Download download(UUID user, Long id) {
        Deliverable d = deliverables.findById(id).orElseThrow(DeliverableException::notFound);
        requireReader(user, team(d.getTeamId()));
        if (d.getType() != DeliverableType.FILE) throw DeliverableException.invalidType();
        return new Download(files.open(d.getFileKey()), d.getOriginalFilename(), d.getContentType(), d.getSizeBytes());
    }
    public record Download(InputStream stream, String filename, String contentType, long sizeBytes) {}

    private void requireWriter(UUID user, Deliverable d, Task task, UpdateDeliverableRequest request, boolean file, boolean delete) {
        access.requireApprovedTeamMember(d.getTeamId(), user);
        if (task != null) { requireTaskWriter(task, user); return; }
        if (user.equals(d.getAuthorId())) return;
        Team team = team(d.getTeamId());
        if (delete || file || request.isDescriptionPresent() || request.getTextOrUrl() != null
                || (!user.equals(team.getLeaderId()) && !user.equals(team.getDeputyId()))) throw ApiException.forbidden();
    }
    private void requireReader(UUID user, Team team) {
        if (spaceMembers.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), user, SpaceMemberRole.MANAGER)) return;
        access.requireApprovedTeamMember(team.getId(), user);
    }
    private Task lockTask(Long taskId, Long teamId) {
        if (taskId == null) return null;
        Task task = tasks.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        requireSameTeam(task, teamId); return task;
    }
    private void requireSameTeam(Task task, Long teamId) { if (!teamId.equals(task.getTeamId())) throw DeliverableException.teamMismatch(); }
    private void requireTaskWriter(Task task, UUID user) {
        if (assignments.findByTaskIdOrderByIdAsc(task.getId()).stream().noneMatch(a -> user.equals(a.getUserId()))) throw ApiException.forbidden();
        if (task.getStatus() != TaskStatus.TODO && task.getStatus() != TaskStatus.IN_PROGRESS) throw TaskException.locked();
    }
    private void requireVersion(Deliverable d, Long expected) { if (!Objects.equals(expected, d.getVersion())) throw TaskException.versionConflict(); }
    private void requireCapacity(Long teamId, long removed, long added) {
        if (deliverables.originalBytes(teamId) - removed + added > TEAM_MAX_BYTES) throw DeliverableException.quotaExceeded();
    }
    private void touch(Task task, boolean changed) {
        if (task != null) tasks.touchDeliverable(task.getId(), now(), changed ? now() : task.getLastActivityAt());
    }
    private Team team(Long id) { return teams.findById(id).orElseThrow(TeamException::teamNotFound); }
    private OffsetDateTime now() { return OffsetDateTime.now(clock); }
    private void validateText(DeliverableType type, String value) {
        if (value == null || value.isBlank()) throw DeliverableException.invalidRequest();
        if (type == DeliverableType.TEXT) { if (value.length() > 20000) throw DeliverableException.invalidRequest(); return; }
        try {
            URI uri = URI.create(value);
            if (type != DeliverableType.URL || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null) throw DeliverableException.invalidRequest();
        } catch (IllegalArgumentException exception) { throw DeliverableException.invalidRequest(); }
    }
}
