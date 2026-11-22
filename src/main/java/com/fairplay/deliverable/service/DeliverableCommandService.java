package com.fairplay.deliverable.service;

import com.fairplay.briefing.service.BriefingEvents;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.ai.service.AiReviewService;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.dto.CreateDeliverableRequest;
import com.fairplay.deliverable.dto.DeliverableResponse;
import com.fairplay.deliverable.dto.UpdateDeliverableRequest;
import com.fairplay.deliverable.dto.UploadDeliverableRequest;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.repository.DeliverableRepository;
import com.fairplay.deliverable.repository.DeliverableRepository.DeliverableContext;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.deliverable.storage.FilePreparationService;
import com.fairplay.deliverable.storage.PreparedFile;
import com.fairplay.evaluation.service.EvaluationWorkGuard;
import com.fairplay.rag.service.RagIndexService;
import com.fairplay.task.entity.Task;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class DeliverableCommandService {
    public static final long TEAM_MAX_BYTES = 1073741824L;
    private final DeliverableRepository deliverableRepository;
    private final BriefingEvents briefingEvents;
    private final TaskRepository taskRepository;
    private final TeamRepository teamRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final MembershipAccess membershipAccess;
    private final FilePreparationService filePreparationService;
    private final FileCleanupService fileCleanupService;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final AiReviewService aiReviewService;
    private final EvaluationWorkGuard evaluationWorkGuard;
    private final RagIndexService ragIndexService;

    public DeliverableCommandService(DeliverableRepository deliverableRepository, TaskRepository taskRepository, TeamRepository teamRepository,
            TaskAssignmentRepository taskAssignmentRepository, MembershipAccess membershipAccess,
            FilePreparationService filePreparationService, FileCleanupService fileCleanupService, Clock clock,
            PlatformTransactionManager transactionManager, TeamMembershipRepository teamMembershipRepository,
            TeamLifecycleGuard teamLifecycleGuard, AiReviewService aiReviewService,
            EvaluationWorkGuard evaluationWorkGuard, RagIndexService ragIndexService, BriefingEvents briefingEvents) {
        this.deliverableRepository = deliverableRepository;
        this.taskRepository = taskRepository;
        this.teamRepository = teamRepository;
        this.taskAssignmentRepository = taskAssignmentRepository;
        this.membershipAccess = membershipAccess;
        this.filePreparationService = filePreparationService;
        this.fileCleanupService = fileCleanupService;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.teamMembershipRepository = teamMembershipRepository;
        this.teamLifecycleGuard = teamLifecycleGuard;
        this.aiReviewService = aiReviewService;
        this.evaluationWorkGuard = evaluationWorkGuard;
        this.ragIndexService = ragIndexService;
        this.briefingEvents = briefingEvents;
    }

    public DeliverableResponse createTextDeliverable(UUID currentUserId, Long teamId, CreateDeliverableRequest request) {
        validateText(request.text());
        return transactionTemplate.execute(transactionStatus -> {
            teamLifecycleGuard.acquireSharedTeamLock(teamId);
            Task task = lockTask(request.taskId(), teamId);
            requireExistingTeam(teamId);
            requireDeliverableCreationAllowed(currentUserId, teamId, task);
            return saveNewDeliverable(task, new Deliverable(teamId, request.taskId(), currentUserId,
                    request.title(), request.description(), DeliverableType.TEXT, request.text(), null, now()));
        });
    }

    public DeliverableResponse createFileDeliverable(UUID currentUserId, Long teamId, UploadDeliverableRequest request, MultipartFile file) {
        // 검사/준비 저장 전에 기본 권한을 확인하고 DB 잠금 이후에도 다시 검사한다.
        requireExistingTeam(teamId);
        membershipAccess.requireApprovedTeamMember(teamId, currentUserId);
        PreparedFile preparedFile = filePreparationService.prepare(file);
        try {
            return transactionTemplate.execute(transactionStatus -> {
                teamLifecycleGuard.acquireSharedTeamLock(teamId);
                Task task = lockTask(request.taskId(), teamId);
                lockTeamFileCapacity(teamId);
                requireDeliverableCreationAllowed(currentUserId, teamId, task);
                requireAvailableTeamFileCapacity(teamId, 0L, preparedFile.sizeBytes());
                fileCleanupService.claimPreparedFile(preparedFile.fileKey());
                return saveNewDeliverable(task, new Deliverable(teamId, request.taskId(), currentUserId,
                        request.title(), request.description(), DeliverableType.FILE, null, preparedFile, now()));
            });
        } catch (RuntimeException exception) {
            fileCleanupService.schedulePreparedFileCleanupNow(preparedFile.fileKey());
            throw exception;
        }
    }

    private void requireDeliverableCreationAllowed(UUID currentUserId, Long teamId, Task task) {
        membershipAccess.requireApprovedTeamMember(teamId, currentUserId);
        evaluationWorkGuard.requireWorkOpen(teamId);
        if (task != null) {
            requireTaskDeliverableModificationPermission(task, currentUserId);
        }
        teamLifecycleGuard.requireWorkUnlocked(teamId);
    }

    private DeliverableResponse saveNewDeliverable(Task task, Deliverable newDeliverable) {
        Deliverable deliverable = deliverableRepository.saveAndFlush(newDeliverable);
        ragIndexService.scheduleCurrentVersion(deliverable);
        updateLinkedTaskAfterDeliverableChange(task, true);
        invalidateCurrentReview(task);
        briefingEvents.recordDeliverableCreated(deliverable.getAuthorId(), deliverable);
        return DeliverableResponse.from(deliverable);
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
        DeliverableContext deliverableContext = getDeliverableContext(deliverableId);
        membershipAccess.requireApprovedTeamMember(deliverableContext.getTeamId(), currentUserId);
        if (deliverableContext.getType() != DeliverableType.FILE || request.getText() != null) {
            throw DeliverableException.invalidRequest();
        }
        return filePreparationService.prepare(file);
    }

    private DeliverableResponse updateDeliverable(UUID currentUserId, Long deliverableId,
            UpdateDeliverableRequest request, PreparedFile replacementFile) {
        DeliverableContext deliverableContext = getDeliverableContext(deliverableId);
        LockedDeliverable locked = lockDeliverableForChange(deliverableId, deliverableContext, replacementFile != null);
        Deliverable deliverable = locked.deliverable();
        Task task = locked.task();
        requireDeliverableUpdatePermission(currentUserId, deliverable, task);
        requireMatchingVersion(deliverable, request.getExpectedVersion());
        teamLifecycleGuard.requireWorkUnlocked(deliverable.getTeamId());
        DeliverableUpdateValues proposedValues = DeliverableUpdateValues.from(deliverable, request);
        validateUpdatedContent(deliverable, request, replacementFile, proposedValues.text());
        if (replacementFile != null) {
            requireAvailableTeamFileCapacity(deliverable.getTeamId(), deliverable.getSizeBytes(), replacementFile.sizeBytes());
            fileCleanupService.claimPreparedFile(replacementFile.fileKey());
            fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
        }
        boolean hasReviewInputChanges = replacementFile != null || !Objects.equals(deliverable.getText(), proposedValues.text());
        boolean hasActualChanges = deliverable.revise(proposedValues.title(), proposedValues.description(),
                proposedValues.text(), replacementFile, now());
        deliverableRepository.flush();
        ragIndexService.scheduleCurrentVersion(deliverable);
        updateLinkedTaskAfterDeliverableChange(task, hasActualChanges);
        if (hasReviewInputChanges) invalidateCurrentReview(task);
        if (hasActualChanges) briefingEvents.recordDeliverableUpdated(currentUserId, deliverable);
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
            DeliverableContext deliverableContext = getDeliverableContext(deliverableId);
            LockedDeliverable locked = lockDeliverableForChange(
                    deliverableId, deliverableContext, deliverableContext.getType() == DeliverableType.FILE);
            Deliverable deliverable = locked.deliverable();
            Task task = locked.task();
            requireDeliverableDeletePermission(currentUserId, deliverable, task);
            requireMatchingVersion(deliverable, expectedVersion);
            teamLifecycleGuard.requireWorkUnlocked(deliverable.getTeamId());
            fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
            deliverableRepository.delete(deliverable);
            deliverableRepository.flush();
            updateLinkedTaskAfterDeliverableChange(task, true);
            invalidateCurrentReview(task);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteDeliverablesForTask(Task task) {
        // 작업 삭제 트랜잭션이 팀 잠금을 유지하고 마감과 동결을 검사한 상태에서 호출한다.
        if (deliverableRepository.existsByTaskIdAndType(task.getId(), DeliverableType.FILE)) {
            lockTeamFileCapacity(task.getTeamId());
        }
        List<Deliverable> linkedDeliverables = deliverableRepository.findByTaskIdForUpdate(task.getId());
        for (Deliverable deliverable : linkedDeliverables) fileCleanupService.enqueueFileCleanup(deliverable.getFileKey());
        deliverableRepository.deleteAll(linkedDeliverables);
        deliverableRepository.flush();
    }

    private DeliverableContext getDeliverableContext(Long deliverableId) {
        return deliverableRepository.findContextById(deliverableId).orElseThrow(DeliverableException::notFound);
    }

    private LockedDeliverable lockDeliverableForChange(Long deliverableId, DeliverableContext context,
            boolean requiresTeamCapacityLock) {
        Long teamId = context.getTeamId();
        teamLifecycleGuard.acquireSharedTeamLock(teamId);
        evaluationWorkGuard.requireWorkOpen(teamId);
        Task task = lockTask(context.getTaskId(), teamId);
        if (requiresTeamCapacityLock) {
            lockTeamFileCapacity(teamId);
        }
        Deliverable deliverable = deliverableRepository.findByIdForUpdate(deliverableId)
                .orElseThrow(DeliverableException::notFound);
        return new LockedDeliverable(deliverable, task);
    }

    private void lockTeamFileCapacity(Long teamId) {
        teamRepository.findByIdForUpdate(teamId).orElseThrow(TeamException::teamNotFound);
    }

    private void requireDeliverableUpdatePermission(UUID currentUserId, Deliverable deliverable, Task task) {
        membershipAccess.requireApprovedTeamMember(deliverable.getTeamId(), currentUserId);
        if (task != null) {
            requireTaskDeliverableModificationPermission(task, currentUserId);
        }
    }

    private void requireDeliverableDeletePermission(UUID currentUserId, Deliverable deliverable, Task task) {
        membershipAccess.requireApprovedTeamMember(deliverable.getTeamId(), currentUserId);
        if (task != null) {
            requireTaskAssigneeWithEditableState(task, currentUserId);
        }
    }

    private Task lockTask(Long taskId, Long teamId) {
        if (taskId == null) return null;
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
        if (!teamId.equals(task.getTeamId())) {
            throw DeliverableException.teamMismatch();
        }
        return task;
    }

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

    private void requireMatchingVersion(Deliverable deliverable, Long expectedVersion) {
        if (!Objects.equals(expectedVersion, deliverable.getVersion())) {
            throw TaskException.versionConflict();
        }
    }

    private void requireAvailableTeamFileCapacity(Long teamId, long removedFileBytes, long addedFileBytes) {
        long resultingTeamFileBytes = deliverableRepository.sumOriginalFileBytesByTeamId(teamId)
                - removedFileBytes + addedFileBytes;
        if (resultingTeamFileBytes > TEAM_MAX_BYTES) {
            throw DeliverableException.quotaExceeded();
        }
    }

    private void updateLinkedTaskAfterDeliverableChange(Task task, boolean hasActualChanges) {
        if (task == null) {
            return;
        }
        taskRepository.updateTaskVersionAndActivity(task.getId(), now(),
                hasActualChanges ? now() : task.getLastActivityAt());
    }

    private void invalidateCurrentReview(Task task) {
        if (task == null) {
            return;
        }
        aiReviewService.invalidateForTaskInputChange(task.getId(), now());
    }

    private void requireExistingTeam(Long teamId) {
        teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private void validateText(String text) {
        if (text == null || text.isBlank() || text.length() > 20000) {
            throw DeliverableException.invalidRequest();
        }
    }

    private record LockedDeliverable(Deliverable deliverable, Task task) {}

    private record DeliverableUpdateValues(String title, String description, String text) {
        private static DeliverableUpdateValues from(Deliverable deliverable, UpdateDeliverableRequest request) {
            return new DeliverableUpdateValues(
                    request.getTitle() == null ? deliverable.getTitle() : request.getTitle(),
                    request.isDescriptionPresent() ? request.getDescription() : deliverable.getDescription(),
                    request.getText() == null ? deliverable.getText() : request.getText());
        }
    }
}
