package com.fairplay.taskcomment.service;

import com.fairplay.assistant.AssistantEvents;
import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.notification.NotificationEvents;
import com.fairplay.task.entity.Task;
import com.fairplay.task.exception.TaskException;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.taskcomment.dto.request.CreateTaskCommentRequest;
import com.fairplay.taskcomment.dto.request.UpdateTaskCommentRequest;
import com.fairplay.taskcomment.dto.response.TaskCommentResponse;
import com.fairplay.taskcomment.entity.TaskComment;
import com.fairplay.taskcomment.exception.TaskCommentException;
import com.fairplay.taskcomment.repository.TaskCommentRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TaskCommentService {
    private final TaskCommentRepository taskCommentRepository;
    private final TaskRepository taskRepository;
    private final UserRepository userRepository;
    private final MembershipAccess membershipAccess;
    private final TeamLifecycleGuard lifecycleGuard;
    private final Clock clock;
    private final NotificationEvents notifications;
    private final AssistantEvents assistantEvents;

    @Transactional(readOnly = true)
    public List<TaskCommentResponse> getComments(UUID userId, Long taskId, int page, int size) {
        Task task = getTask(taskId);
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        return responses(taskCommentRepository.findByTaskIdOrderByCreatedAtAscIdAsc(taskId, PageRequest.of(page, size)));
    }

    public TaskCommentResponse create(UUID userId, Long taskId, CreateTaskCommentRequest request) {
        String content = normalizeContent(request.content());
        lifecycleGuard.workForTask(taskId);
        Task task = lockTask(taskId);
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        TaskComment comment = taskCommentRepository.saveAndFlush(new TaskComment(taskId, userId, content, now()));
        notifications.commentCreated(userId, task.getTeamId(), taskId, comment.getId());
        assistantEvents.teamChange(userId, task.getTeamId(), "TASK", taskId, task.getTitle(), "COMMENT_ADDED",
                null, null, comment.getId(), comment.getCreatedAt());
        return TaskCommentResponse.from(comment, authorName(userId));
    }

    public TaskCommentResponse update(UUID userId, Long commentId, UpdateTaskCommentRequest request) {
        String content = normalizeContent(request.content());
        LockedComment locked = lockCommentForWrite(commentId);
        TaskComment comment = locked.comment();
        Task task = locked.task();
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        requireAuthor(comment, userId);
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        comment.revise(content, now());
        taskCommentRepository.flush();
        return TaskCommentResponse.from(comment, authorName(comment.getAuthorId()));
    }

    public void delete(UUID userId, Long commentId) {
        LockedComment locked = lockCommentForWrite(commentId);
        TaskComment comment = locked.comment();
        Task task = locked.task();
        membershipAccess.requireApprovedTeamMember(task.getTeamId(), userId);
        requireAuthor(comment, userId);
        lifecycleGuard.requireWorkUnlocked(task.getTeamId());
        notifications.cancelComment(commentId);
        taskCommentRepository.delete(comment);
        taskCommentRepository.flush();
    }

    private LockedComment lockCommentForWrite(Long commentId) {
        Long taskId = taskCommentRepository.findTaskIdById(commentId).orElseThrow(TaskCommentException::notFound);
        lifecycleGuard.workForTask(taskId, TaskCommentException::notFound);
        Task task = lockTask(taskId);
        TaskComment comment = taskCommentRepository.findByIdForUpdate(commentId).orElseThrow(TaskCommentException::notFound);
        return new LockedComment(task, comment);
    }

    private Task lockTask(Long taskId) {
        return taskRepository.findByIdForUpdate(taskId).orElseThrow(TaskException::notFound);
    }

    private Task getTask(Long taskId) {
        return taskRepository.findById(taskId).orElseThrow(TaskException::notFound);
    }

    private List<TaskCommentResponse> responses(List<TaskComment> comments) {
        Map<UUID, String> authorNames = userRepository.findAllById(comments.stream().map(TaskComment::getAuthorId).distinct().toList())
                .stream().collect(Collectors.toMap(User::getId, User::getName));
        return comments.stream().map(comment -> TaskCommentResponse.from(comment, authorNames.get(comment.getAuthorId()))).toList();
    }

    private String authorName(UUID authorId) {
        return userRepository.findById(authorId).map(User::getName).orElseThrow(ApiException::forbidden);
    }

    private void requireAuthor(TaskComment comment, UUID userId) {
        if (!comment.getAuthorId().equals(userId)) throw ApiException.forbidden();
    }

    private String normalizeContent(String content) {
        if (content == null) throw ApiException.invalidRequest();
        String normalized = content.strip();
        if (normalized.isEmpty() || normalized.length() > 2000) throw ApiException.invalidRequest();
        return normalized;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private record LockedComment(Task task, TaskComment comment) {
    }
}
