package com.fairplay.deliverable.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.ai.repository.TaskAiReviewRepository;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.DeliverableSearchRequest;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.repository.DeliverableSearchSpecification;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.deliverable.storage.FilePreparationService;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.deliverable.storage.PreparedFile;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.rag.service.RagIndexService;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.task.entity.Task;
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
import java.time.Clock;
import java.time.LocalDateTime;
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
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamLifecycleGuard lifecycleGuard;
    private final TaskAiReviewRepository aiReviewRepository;
    private final EvaluationWorkGuard evaluationWorkGuard;
    private final RagIndexService ragIndexService;

    public DeliverableService(DeliverableRepository deliverableRepository, TaskRepository taskRepository, TeamRepository teamRepository,
            TaskAssignmentRepository taskAssignmentRepository, MembershipAccess membershipAccess, SpaceMembershipRepository spaceMembershipRepository,
            FilePreparationService filePreparationService, FileCleanupService fileCleanupService, LocalFileStore localFileStore, Clock clock,
            PlatformTransactionManager transactionManager, TeamMembershipRepository teamMembershipRepository,
            TeamLifecycleGuard lifecycleGuard, TaskAiReviewRepository aiReviewRepository,
            EvaluationWorkGuard evaluationWorkGuard, RagIndexService ragIndexService) {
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
        this.teamMembershipRepository = teamMembershipRepository;
        this.lifecycleGuard = lifecycleGuard;
        this.aiReviewRepository = aiReviewRepository;
        this.evaluationWorkGuard = evaluationWorkGuard;
        this.ragIndexService = ragIndexService;
    }

    @Transactional(readOnly = true)
    public List<DeliverableResponse> list(UUID currentUserId, Long teamId, Long taskId, int page, int size) {
        return list(currentUserId, teamId, taskId, page, size, DeliverableSearchRequest.defaults());
    }

    @Transactional(readOnly = true)
    public List<DeliverableResponse> list(UUID currentUserId, Long teamId, Long taskId, int page, int size,
            DeliverableSearchRequest search) {
        Team team = getExistingTeam(teamId);
        requireDeliverableReadPermission(currentUserId, team);
        if (taskId != null) requireSameTeam(taskRepository.findById(taskId).orElseThrow(TaskException::notFound), teamId);
        if (taskId != null && search.isUnlinkedOnly()) throw DeliverableException.invalidRequest();
        var deliverablePage = deliverableRepository.findAll(DeliverableSearchSpecification.matching(teamId, taskId, search),
                PageRequest.of(page, size, search.sortOrder()));
        return deliverablePage.stream().map(DeliverableResponse::from).toList();
    }

    public DeliverableResponse create(UUID currentUserId, Long teamId, CreateDeliverableRequest request) {
        validateText(request.text());
        return transactionTemplate.execute(transactionStatus -> {
            lifecycleGuard.work(teamId);
            Task task = lockTask(request.taskId(), teamId);
            getExistingTeam(teamId);
            membershipAccess.requireApprovedTeamMember(teamId, currentUserId);
            evaluationWorkGuard.requireWorkOpen(teamId);
            if (task != null) requireTaskDeliverableModificationPermission(task, currentUserId);
            lifecycleGuard.requireWorkUnlocked(teamId);
            Deliverable deliverable = deliverableRepository.saveAndFlush(new Deliverable(teamId, request.taskId(), currentUserId, request.title(),
                    request.description(), request.category(), DeliverableType.TEXT, request.text(), null, now()));
            ragIndexService.scheduleCurrentVersion(deliverable);
            updateLinkedTaskAfterDeliverableChange(task, true);
            invalidateCurrentReview(task);
            return DeliverableResponse.from(deliverable);
        });
    }

    public DeliverableResponse upload(UUID currentUserId, Long teamId, UploadDeliverableRequest request, MultipartFile file) {
        // 검사/준비 저장 전에 기본 권한을 확인하고 DB 잠금 이후에도 다시 검사한다.
        getExistingTeam(teamId);
        membershipAccess.requireApprovedTeamMember(teamId, currentUserId);
        PreparedFile preparedFile = filePreparationService.prepare(file);
        try {
            return transactionTemplate.execute(transactionStatus -> {
                lifecycleGuard.work(teamId);
                Task task = lockTask(request.taskId(), teamId);
                teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
                membershipAccess.requireApprovedTeamMember(teamId, currentUserId);
                evaluationWorkGuard.requireWorkOpen(teamId);
                if (task != null) requireTaskDeliverableModificationPermission(task, currentUserId);
                lifecycleGuard.requireWorkUnlocked(teamId);
                requireAvailableTeamFileCapacity(teamId, 0L, preparedFile.sizeBytes());
                fileCleanupService.claimPreparedFileForDeliverable(preparedFile.fileKey());
                Deliverable deliverable = deliverableRepository.saveAndFlush(new Deliverable(teamId, request.taskId(), currentUserId,
                        request.title(), request.description(), request.category(), DeliverableType.FILE, null, preparedFile, now()));
                ragIndexService.scheduleCurrentVersion(deliverable);
                updateLinkedTaskAfterDeliverableChange(task, true);
                invalidateCurrentReview(task);
                return DeliverableResponse.from(deliverable);
            });
        } catch (RuntimeException exception) {
            fileCleanupService.schedulePreparedFileCleanupNow(preparedFile.fileKey());
            throw exception;
        }
    }

    public DeliverableResponse update(UUID currentUserId, Long deliverableId, UpdateDeliverableRequest request, MultipartFile file) {
        if (!request.hasChanges() && file == null) throw DeliverableException.invalidRequest();
        PreparedFile replacementFile = prepareReplacementFile(currentUserId, deliverableId, request, file);
        try {
            return transactionTemplate.execute(transactionStatus ->
                    updateDeliverable(currentUserId, deliverableId, request, replacementFile));
        } catch (RuntimeException exception) {
            if (replacementFile != null) fileCleanupService.schedulePreparedFileCleanupNow(replacementFile.fileKey());
            throw exception;
        }
    }

    private PreparedFile prepareReplacementFile(UUID currentUserId, Long deliverableId,
            UpdateDeliverableRequest request, MultipartFile file) {
        if (file == null) return null;
        var deliverableContext = deliverableRepository.findContextById(deliverableId).orElseThrow(DeliverableException::notFound);
        membershipAccess.requireApprovedTeamMember(deliverableContext.getTeamId(), currentUserId);
        if (deliverableContext.getType() != DeliverableType.FILE || request.getText() != null) {
            throw DeliverableException.invalidRequest();
        }
        return filePreparationService.prepare(file);
    }

    private DeliverableResponse updateDeliverable(UUID currentUserId, Long deliverableId,
            UpdateDeliverableRequest request, PreparedFile replacementFile) {
        var deliverableContext = deliverableRepository.findContextById(deliverableId).orElseThrow(DeliverableException::notFound);
        lifecycleGuard.work(deliverableContext.getTeamId());
        evaluationWorkGuard.requireWorkOpen(deliverableContext.getTeamId());
        Task task = lockTask(deliverableContext.getTaskId(), deliverableContext.getTeamId());
        if (replacementFile != null) {
            teamRepository.findByIdForUpdate(deliverableContext.getTeamId()).orElseThrow(TeamException::teamNotFound);
        }
        Deliverable deliverable = deliverableRepository.findByIdForUpdate(deliverableId).orElseThrow(DeliverableException::notFound);
        requireDeliverableUpdatePermission(currentUserId, deliverable, task, request, replacementFile);
        requireMatchingVersion(deliverable, request.getExpectedVersion());
        lifecycleGuard.requireWorkUnlocked(deliverable.getTeamId());
        DeliverableUpdateValues proposedValues = DeliverableUpdateValues.from(deliverable, request);
        validateUpdatedContent(deliverable, request, replacementFile, proposedValues.text());
        if (replacementFile != null) {
            requireAvailableTeamFileCapacity(deliverable.getTeamId(), deliverable.getSizeBytes(), replacementFile.sizeBytes());
            fileCleanupService.claimPreparedFileForDeliverable(replacementFile.fileKey());
            fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
        }
        boolean hasReviewInputChanges = replacementFile != null || !Objects.equals(deliverable.getText(), proposedValues.text());
        boolean hasActualChanges = deliverable.revise(proposedValues.title(), proposedValues.description(),
                proposedValues.category(), proposedValues.text(), replacementFile, now());
        deliverableRepository.flush();
        ragIndexService.scheduleCurrentVersion(deliverable);
        updateLinkedTaskAfterDeliverableChange(task, hasActualChanges);
        if (hasReviewInputChanges) invalidateCurrentReview(task);
        return DeliverableResponse.from(deliverable);
    }

    private void validateUpdatedContent(Deliverable deliverable, UpdateDeliverableRequest request,
            PreparedFile replacementFile, String text) {
        if (deliverable.getType() == DeliverableType.FILE) {
            if (request.getText() != null) throw DeliverableException.invalidRequest();
            return;
        }
        if (replacementFile != null) throw DeliverableException.invalidRequest();
        validateText(text);
    }

    public void delete(UUID currentUserId, Long deliverableId, Long expectedVersion) {
        transactionTemplate.executeWithoutResult(transactionStatus -> {
            var deliverableContext = deliverableRepository.findContextById(deliverableId).orElseThrow(DeliverableException::notFound);
            lifecycleGuard.work(deliverableContext.getTeamId());
            evaluationWorkGuard.requireWorkOpen(deliverableContext.getTeamId());
            Task task = lockTask(deliverableContext.getTaskId(), deliverableContext.getTeamId());
            if (deliverableContext.getType() == DeliverableType.FILE) teamRepository.findByIdForUpdate(deliverableContext.getTeamId()).orElseThrow(TeamException::teamNotFound);
            Deliverable deliverable = deliverableRepository.findByIdForUpdate(deliverableId).orElseThrow(DeliverableException::notFound);
            requireDeliverableDeletePermission(currentUserId, deliverable, task);
            requireMatchingVersion(deliverable, expectedVersion);
            lifecycleGuard.requireWorkUnlocked(deliverable.getTeamId());
            fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
            deliverableRepository.delete(deliverable);
            deliverableRepository.flush();
            updateLinkedTaskAfterDeliverableChange(task, true);
            invalidateCurrentReview(task);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteForTask(Task task) {
        lifecycleGuard.work(task.getTeamId());
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        evaluationWorkGuard.requireWorkOpen(task.getTeamId());
        if (deliverableRepository.existsByTaskIdAndType(task.getId(), DeliverableType.FILE)) {
            teamRepository.findByIdForUpdate(task.getTeamId()).orElseThrow(TeamException::teamNotFound);
        }
        List<Deliverable> linkedDeliverables = deliverableRepository.findByTaskIdForUpdate(task.getId());
        for (Deliverable deliverable : linkedDeliverables) fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
        deliverableRepository.deleteAll(linkedDeliverables);
        deliverableRepository.flush();
    }

    @Transactional(readOnly = true)
    public Download download(UUID currentUserId, Long deliverableId) {
        Deliverable deliverable = deliverableRepository.findById(deliverableId).orElseThrow(DeliverableException::notFound);
        requireDeliverableReadPermission(currentUserId, getExistingTeam(deliverable.getTeamId()));
        if (deliverable.getType() != DeliverableType.FILE) throw DeliverableException.invalidType();
        return new Download(localFileStore.open(deliverable.getFileKey()), deliverable.getOriginalFilename(), deliverable.getContentType(), deliverable.getSizeBytes());
    }
    public record Download(InputStream stream, String filename, String contentType, long sizeBytes) {}

    private void requireDeliverableUpdatePermission(UUID currentUserId, Deliverable deliverable, Task task,
            UpdateDeliverableRequest request, PreparedFile replacementFile) {
        membershipAccess.requireApprovedTeamMember(deliverable.getTeamId(), currentUserId);
        if (task != null) {
            requireTaskDeliverableModificationPermission(task, currentUserId);
            return;
        }
        if (currentUserId.equals(deliverable.getAuthorId())) return;
        Team team = getExistingTeam(deliverable.getTeamId());
        if (replacementFile != null || request.isDescriptionPresent() || request.getText() != null) {
            throw ApiException.forbidden();
        }
        if (!currentUserId.equals(team.getLeaderId())) {
            throw ApiException.forbidden();
        }
    }

    private void requireDeliverableDeletePermission(UUID currentUserId, Deliverable deliverable, Task task) {
        membershipAccess.requireApprovedTeamMember(deliverable.getTeamId(), currentUserId);
        if (task != null) {
            requireTaskAssigneeWithEditableState(task, currentUserId);
            return;
        }
        if (!currentUserId.equals(deliverable.getAuthorId())) throw ApiException.forbidden();
    }
    private void requireDeliverableReadPermission(UUID currentUserId, Team team) {
        if (spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(team.getSpaceId(), currentUserId, SpaceMemberRole.MANAGER)) return;
        membershipAccess.requireApprovedTeamMember(team.getId(), currentUserId);
    }
    private Task lockTask(Long taskId, Long teamId) {
        if (taskId == null) return null;
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        requireSameTeam(task, teamId);
        return task;
    }
    private void requireSameTeam(Task task, Long teamId) { if (!teamId.equals(task.getTeamId())) throw DeliverableException.teamMismatch(); }
    private void requireTaskDeliverableModificationPermission(Task task, UUID currentUserId) {
        requireTaskAssigneeWithEditableState(task, currentUserId);
        if (teamMembershipRepository.countByTeamIdAndStatus(task.getTeamId(), TeamMembershipStatus.APPROVED) < 2) {
            throw TaskException.insufficientTeamMembers();
        }
    }

    private void requireTaskAssigneeWithEditableState(Task task, UUID currentUserId) {
        if (taskAssignmentRepository.findByTaskIdOrderByIdAsc(task.getId()).stream()
                .noneMatch(assignment -> currentUserId.equals(assignment.getUserId()))) {
            throw ApiException.forbidden();
        }
        if (!task.getStatus().isEditable()) {
            throw TaskException.locked();
        }
    }
    private void requireMatchingVersion(Deliverable deliverable, Long expectedVersion) { if (!Objects.equals(expectedVersion, deliverable.getVersion())) throw TaskException.versionConflict(); }
    private void requireAvailableTeamFileCapacity(Long teamId, long removedFileBytes, long addedFileBytes) {
        if (deliverableRepository.sumOriginalFileBytesByTeamId(teamId) - removedFileBytes + addedFileBytes > TEAM_MAX_BYTES) throw DeliverableException.quotaExceeded();
    }
    private void updateLinkedTaskAfterDeliverableChange(Task task, boolean hasActualChanges) {
        if (task != null) taskRepository.updateTaskVersionAndActivityForDeliverableChange(task.getId(), now(), hasActualChanges ? now() : task.getLastActivityAt());
    }
    private void invalidateCurrentReview(Task task) {
        if (task != null) aiReviewRepository.invalidateCurrentInput(task.getId(), now());
    }
    private Team getExistingTeam(Long teamId) { return teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound); }
    private LocalDateTime now() { return LocalDateTime.now(clock); }
    private void validateText(String text) {
        if (text == null || text.isBlank() || text.length() > 20000) throw DeliverableException.invalidRequest();
    }

    private record DeliverableUpdateValues(String title, String description, DeliverableCategory category, String text) {
        private static DeliverableUpdateValues from(Deliverable deliverable, UpdateDeliverableRequest request) {
            return new DeliverableUpdateValues(
                    request.getTitle() == null ? deliverable.getTitle() : request.getTitle(),
                    request.isDescriptionPresent() ? request.getDescription() : deliverable.getDescription(),
                    request.getCategory() == null ? deliverable.getCategory() : request.getCategory(),
                    request.getText() == null ? deliverable.getText() : request.getText());
        }
    }
}
