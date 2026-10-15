package com.fairplay.dashboard.repository;

import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskStatus;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface MemberContributionRepository extends Repository<Task, Long> {
    interface AssignedTask {
        Long getTaskId();
        String getTitle();
        TaskStatus getStatus();
        int getWeight();
        OffsetDateTime getStartAt();
        OffsetDateTime getDueAt();
        int getAllocationPercent();
        String getContributionDescription();
        OffsetDateTime getContributionUpdatedAt();
        Long getTaskVersion();
    }

    interface LinkedDeliverable {
        Long getTaskId();
        Long getId();
        String getTitle();
        DeliverableCategory getCategory();
        DeliverableType getType();
        Long getVersion();
    }

    @Query("""
            select task.id as taskId, task.title as title, task.status as status, task.weight as weight,
                task.startAt as startAt, task.dueAt as dueAt, assignment.allocationPercent as allocationPercent,
                assignment.contributionDescription as contributionDescription,
                assignment.contributionUpdatedAt as contributionUpdatedAt, task.version as taskVersion
            from Task task, TaskAssignment assignment
            where assignment.taskId = task.id and task.teamId = :teamId and assignment.userId = :userId
            order by task.createdAt desc, task.id desc
            """)
    List<AssignedTask> findAssignedTasks(@Param("teamId") Long teamId, @Param("userId") UUID userId);

    @Query("""
            select deliverable.taskId as taskId, deliverable.id as id, deliverable.title as title,
                deliverable.category as category, deliverable.type as type, deliverable.version as version
            from Deliverable deliverable
            where deliverable.teamId = :teamId and deliverable.taskId in :taskIds
            order by deliverable.id
            """)
    List<LinkedDeliverable> findLinkedDeliverables(@Param("teamId") Long teamId, @Param("taskIds") List<Long> taskIds);
}
