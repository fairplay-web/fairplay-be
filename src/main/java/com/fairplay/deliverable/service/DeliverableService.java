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
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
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
    private final DeliverableRepository deliverableRepository;
    private final TaskRepository taskRepository;
    private final TeamRepository teamRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final MembershipAccess membershipAccess;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final FilePreparationService filePreparationService;
    private final FileCleanupService fileCleanupService;
    private final LocalFileStore localFileStore;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;
    private final TeamMembershipRepository teamMemberships;
    private final TeamLifecycleGuard lifecycleGuard;

    public DeliverableService(DeliverableRepository deliverableRepository, TaskRepository taskRepository, TeamRepository teamRepository,
            TaskAssignmentRepository taskAssignmentRepository, MembershipAccess membershipAccess, SpaceMembershipRepository spaceMembershipRepository,
            FilePreparationService filePreparationService, FileCleanupService fileCleanupService, LocalFileStore localFileStore, Clock clock,
            PlatformTransactionManager transactionManager, TeamMembershipRepository teamMemberships,
            TeamLifecycleGuard lifecycleGuard) {
        this.deliverableRepository = deliverableRepository;
        this.taskRepository = taskRepository;
        this.teamRepository = teamRepository;
        this.taskAssignmentRepository = taskAssignmentRepository;
        this.membershipAccess = membershipAccess;
        this.spaceMembershipRepository = spaceMembershipRepository;
        this.filePreparationService = filePreparationService;
        this.fileCleanupService = fileCleanupService;
        this.localFileStore = localFileStore;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.teamMemberships = teamMemberships;
        this.lifecycleGuard = lifecycleGuard;
    }

    @Transactional(readOnly = true)
    public List<DeliverableResponse> list(UUID currentUserId, Long teamId, Long taskId, int page, int size) {
        Team team = getExistingTeam(teamId); requireDeliverableReadPermission(currentUserId, team);
        if (taskId != null) requireSameTeam(taskRepository.findById(taskId).orElseThrow(TaskException::notFound), teamId);
        var deliverablePage = taskId == null ? deliverableRepository.findByTeamIdOrderByCreatedAtDescIdDesc(teamId, PageRequest.of(page, size))
                : deliverableRepository.findByTeamIdAndTaskIdOrderByCreatedAtDescIdDesc(teamId, taskId, PageRequest.of(page, size));
        return deliverablePage.stream().map(DeliverableResponse::from).toList();
    }

    public DeliverableResponse create(UUID currentUserId, Long teamId, CreateDeliverableRequest request) {
        if (request.type() == DeliverableType.FILE) throw DeliverableException.invalidRequest();
        validateTextOrUrl(request.type(), request.textOrUrl());
        return transactionTemplate.execute(transactionStatus -> {
            lifecycleGuard.work(teamId);
            Task task = lockTask(request.taskId(), teamId);
            getExistingTeam(teamId); membershipAccess.requireApprovedTeamMember(teamId, currentUserId);
            if (task != null) requireTaskDeliverableModificationPermission(task, currentUserId);
            lifecycleGuard.requireWorkUnlocked(teamId);
            Deliverable deliverable = deliverableRepository.saveAndFlush(new Deliverable(teamId, request.taskId(), currentUserId, request.title(),
                    request.description(), request.category(), request.type(), request.textOrUrl(), null, now()));
            updateLinkedTaskAfterDeliverableChange(task, true);
            return DeliverableResponse.from(deliverable);
        });
    }

    public DeliverableResponse upload(UUID currentUserId, Long teamId, UploadDeliverableRequest request, MultipartFile file) {
        // 검사/준비 저장 전에 기본 권한을 확인하고 DB 잠금 이후에도 다시 검사한다.
        getExistingTeam(teamId); membershipAccess.requireApprovedTeamMember(teamId, currentUserId);
        PreparedFile preparedFile = filePreparationService.prepare(file);
        try {
            return transactionTemplate.execute(transactionStatus -> {
                lifecycleGuard.work(teamId);
                Task task = lockTask(request.taskId(), teamId);
                teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
                membershipAccess.requireApprovedTeamMember(teamId, currentUserId);
                if (task != null) requireTaskDeliverableModificationPermission(task, currentUserId);
                lifecycleGuard.requireWorkUnlocked(teamId);
                requireAvailableTeamFileCapacity(teamId, 0L, preparedFile.sizeBytes());
                fileCleanupService.claimPreparedFileForDeliverable(preparedFile.fileKey());
                Deliverable deliverable = deliverableRepository.saveAndFlush(new Deliverable(teamId, request.taskId(), currentUserId,
                        request.title(), request.description(), request.category(), DeliverableType.FILE, null, preparedFile, now()));
                updateLinkedTaskAfterDeliverableChange(task, true);
                return DeliverableResponse.from(deliverable);
            });
        } catch (RuntimeException exception) { fileCleanupService.schedulePreparedFileCleanupNow(preparedFile.fileKey()); throw exception; }
    }

    public DeliverableResponse update(UUID currentUserId, Long deliverableId, UpdateDeliverableRequest request, MultipartFile file) {
        if (!request.hasChanges() && file == null) throw DeliverableException.invalidRequest();
        PreparedFile preparedFile = null;
        if (file != null) {
            var deliverableContext = deliverableRepository.findContextById(deliverableId).orElseThrow(DeliverableException::notFound);
            membershipAccess.requireApprovedTeamMember(deliverableContext.getTeamId(), currentUserId);
            if (deliverableContext.getType() != DeliverableType.FILE || request.getTextOrUrl() != null) throw DeliverableException.invalidRequest();
            preparedFile = filePreparationService.prepare(file);
        }
        PreparedFile replacementFile = preparedFile;
        try {
            return transactionTemplate.execute(transactionStatus -> {
                var deliverableContext = deliverableRepository.findContextById(deliverableId).orElseThrow(DeliverableException::notFound);
                lifecycleGuard.work(deliverableContext.getTeamId());
                Task task = lockTask(deliverableContext.getTaskId(), deliverableContext.getTeamId());
                if (replacementFile != null) teamRepository.findByIdForUpdate(deliverableContext.getTeamId()).orElseThrow(TeamException::teamNotFound);
                Deliverable deliverable = deliverableRepository.findByIdForUpdate(deliverableId).orElseThrow(DeliverableException::notFound);
                requireDeliverableModificationPermission(currentUserId, deliverable, task, request, replacementFile != null, false);
                requireMatchingVersion(deliverable, request.getExpectedVersion());
                lifecycleGuard.requireWorkUnlocked(deliverable.getTeamId());
                String title = request.getTitle() == null ? deliverable.getTitle() : request.getTitle();
                String description = request.isDescriptionPresent() ? request.getDescription() : deliverable.getDescription();
                var category = request.getCategory() == null ? deliverable.getCategory() : request.getCategory();
                String textOrUrl = request.getTextOrUrl() == null ? deliverable.getTextOrUrl() : request.getTextOrUrl();
                if (deliverable.getType() == DeliverableType.FILE) {
                    if (request.getTextOrUrl() != null) throw DeliverableException.invalidRequest();
                } else { if (replacementFile != null) throw DeliverableException.invalidRequest(); validateTextOrUrl(deliverable.getType(), textOrUrl); }
                if (replacementFile != null) {
                    requireAvailableTeamFileCapacity(deliverable.getTeamId(), deliverable.getSizeBytes(), replacementFile.sizeBytes());
                    fileCleanupService.claimPreparedFileForDeliverable(replacementFile.fileKey());
                    fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
                }
                boolean hasActualChanges = deliverable.revise(title, description, category, textOrUrl, replacementFile, now());
                deliverableRepository.flush();
                updateLinkedTaskAfterDeliverableChange(task, hasActualChanges);
                return DeliverableResponse.from(deliverable);
            });
        } catch (RuntimeException exception) {
            if (replacementFile != null) fileCleanupService.schedulePreparedFileCleanupNow(replacementFile.fileKey());
            throw exception;
        }
    }

    public void delete(UUID currentUserId, Long deliverableId, Long expectedVersion) {
        transactionTemplate.executeWithoutResult(transactionStatus -> {
            var deliverableContext = deliverableRepository.findContextById(deliverableId).orElseThrow(DeliverableException::notFound);
            lifecycleGuard.work(deliverableContext.getTeamId());
            Task task = lockTask(deliverableContext.getTaskId(), deliverableContext.getTeamId());
            if (deliverableContext.getType() == DeliverableType.FILE) teamRepository.findByIdForUpdate(deliverableContext.getTeamId()).orElseThrow(TeamException::teamNotFound);
            Deliverable deliverable = deliverableRepository.findByIdForUpdate(deliverableId).orElseThrow(DeliverableException::notFound);
            requireDeliverableModificationPermission(currentUserId, deliverable, task, null, false, true);
            requireMatchingVersion(deliverable, expectedVersion);
            lifecycleGuard.requireWorkUnlocked(deliverable.getTeamId());
            fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
            deliverableRepository.delete(deliverable); deliverableRepository.flush();
            updateLinkedTaskAfterDeliverableChange(task, true);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteForTask(Task task) {
        lifecycleGuard.work(task.getTeamId());
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        if (deliverableRepository.existsByTaskIdAndType(task.getId(), DeliverableType.FILE)) {
            teamRepository.findByIdForUpdate(task.getTeamId()).orElseThrow(TeamException::teamNotFound);
        }
        List<Deliverable> linkedDeliverables = deliverableRepository.findByTaskIdForUpdate(task.getId());
        for (Deliverable deliverable : linkedDeliverables) fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
        deliverableRepository.deleteAll(linkedDeliverables); deliverableRepository.flush();
    }

    @Transactional(readOnly = true)
    public Download download(UUID currentUserId, Long deliverableId) {
        Deliverable deliverable = deliverableRepository.findById(deliverableId).orElseThrow(DeliverableException::notFound);
        requireDeliverableReadPermission(currentUserId, getExistingTeam(deliverable.getTeamId()));
        if (deliverable.getType() != DeliverableType.FILE) throw DeliverableException.invalidType();
        return new Download(localFileStore.open(deliverable.getFileKey()), deliverable.getOriginalFilename(), deliverable.getContentType(), deliverable.getSizeBytes());
    }
    public record Download(InputStream stream, String filename, String contentType, long sizeBytes) {}

    private void requireDeliverableModificationPermission(UUID currentUserId, Deliverable deliverable, Task task,
            UpdateDeliverableRequest request, boolean hasReplacementFile, boolean isDeleteRequest) {
        membershipAccess.requireApprovedTeamMember(deliverable.getTeamId(), currentUserId);
        if (task != null) { requireTaskDeliverableModificationPermission(task, currentUserId, !isDeleteRequest); return; }
        if (currentUserId.equals(deliverable.getAuthorId())) return;
        Team team = getExistingTeam(deliverable.getTeamId());
        if (isDeleteRequest || hasReplacementFile || request.isDescriptionPresent() || request.getTextOrUrl() != null
                || (!currentUserId.equals(team.getLeaderId()) && !currentUserId.equals(team.getDeputyId()))) throw ApiException.forbidden();
    }
    private void requireDeliverableReadPermission(UUID currentUserId, Team team) {
        if (spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), currentUserId, SpaceMemberRole.MANAGER)) return;
        membershipAccess.requireApprovedTeamMember(team.getId(), currentUserId);
    }
    private Task lockTask(Long taskId, Long teamId) {
        if (taskId == null) return null;
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        requireSameTeam(task, teamId); return task;
    }
    private void requireSameTeam(Task task, Long teamId) { if (!teamId.equals(task.getTeamId())) throw DeliverableException.teamMismatch(); }
    private void requireTaskDeliverableModificationPermission(Task task, UUID currentUserId) {
        requireTaskDeliverableModificationPermission(task, currentUserId, true);
    }
    private void requireTaskDeliverableModificationPermission(Task task, UUID currentUserId, boolean requireMinimumMembers) {
        if (taskAssignmentRepository.findByTaskIdOrderByIdAsc(task.getId()).stream().noneMatch(assignment -> currentUserId.equals(assignment.getUserId()))) throw ApiException.forbidden();
        if (task.getStatus() != TaskStatus.TODO && task.getStatus() != TaskStatus.IN_PROGRESS) throw TaskException.locked();
        if (requireMinimumMembers && teamMemberships.countByTeamIdAndStatus(task.getTeamId(), TeamMembershipStatus.APPROVED) < 2) {
            throw TaskException.insufficientTeamMembers();
        }
    }
    private void requireMatchingVersion(Deliverable deliverable, Long expectedVersion) { if (!Objects.equals(expectedVersion, deliverable.getVersion())) throw TaskException.versionConflict(); }
    private void requireAvailableTeamFileCapacity(Long teamId, long removedFileBytes, long addedFileBytes) {
        if (deliverableRepository.sumOriginalFileBytesByTeamId(teamId) - removedFileBytes + addedFileBytes > TEAM_MAX_BYTES) throw DeliverableException.quotaExceeded();
    }
    private void updateLinkedTaskAfterDeliverableChange(Task task, boolean hasActualChanges) {
        if (task != null) taskRepository.updateTaskVersionAndActivityForDeliverableChange(task.getId(), now(), hasActualChanges ? now() : task.getLastActivityAt());
    }
    private Team getExistingTeam(Long teamId) { return teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound); }
    private OffsetDateTime now() { return OffsetDateTime.now(clock); }
    private void validateTextOrUrl(DeliverableType type, String value) {
        if (value == null || value.isBlank()) throw DeliverableException.invalidRequest();
        if (type == DeliverableType.TEXT) { if (value.length() > 20000) throw DeliverableException.invalidRequest(); return; }
        try {
            URI uri = URI.create(value);
            if (type != DeliverableType.URL || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null) throw DeliverableException.invalidRequest();
        } catch (IllegalArgumentException exception) { throw DeliverableException.invalidRequest(); }
    }
}
