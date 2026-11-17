package com.fairplay.deliverable.repository;

import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableType;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DeliverableRepository extends JpaRepository<Deliverable, Long>, JpaSpecificationExecutor<Deliverable> {
    interface ReportMaterial {
        Long getId(); Long getTaskId(); String getTitle(); DeliverableType getType();
        Long getVersion(); LocalDateTime getUpdatedAt();
    }
    @Query("select d.id as id, d.taskId as taskId, d.title as title, d.type as type, d.version as version, d.updatedAt as updatedAt "
            + "from Deliverable d where d.teamId = :teamId and d.taskId in :taskIds order by d.id")
    List<ReportMaterial> findReportMaterials(@Param("teamId") Long teamId, @Param("taskIds") List<Long> taskIds);
    interface DeliverableContext { Long getTeamId(); Long getTaskId(); DeliverableType getType(); }
    interface SourceVersion { Long getId(); Long getTeamId(); Long getVersion(); }
    @Query("select d.id as id, d.teamId as teamId, d.version as version from Deliverable d where d.id in :ids")
    List<SourceVersion> findSourceVersionsByIdIn(@Param("ids") List<Long> ids);
    @Query("select d.teamId as teamId, d.taskId as taskId, d.type as type from Deliverable d where d.id = :id")
    Optional<DeliverableContext> findContextById(@Param("id") Long id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Deliverable d where d.id = :id")
    Optional<Deliverable> findByIdForUpdate(@Param("id") Long id);
    List<Deliverable> findByTeamIdOrderByCreatedAtDescIdDesc(Long teamId, Pageable pageable);
    List<Deliverable> findByTeamIdAndTaskIdOrderByCreatedAtDescIdDesc(Long teamId, Long taskId, Pageable pageable);
    List<Deliverable> findByTaskIdOrderByIdAsc(Long taskId);
    boolean existsByTaskId(Long taskId);
    @Query("select distinct d.taskId from Deliverable d where d.taskId in :taskIds")
    List<Long> findTaskIdsWithDeliverables(@Param("taskIds") List<Long> taskIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Deliverable d where d.taskId = :taskId order by d.id")
    List<Deliverable> findByTaskIdForUpdate(@Param("taskId") Long taskId);
    @Query("select coalesce(sum(d.sizeBytes),0) from Deliverable d where d.teamId = :teamId")
    long sumOriginalFileBytesByTeamId(@Param("teamId") Long teamId);
    boolean existsByTaskIdAndType(Long taskId, DeliverableType type);

    int countByTeamId(Long teamId);

    @Query("select d.fileKey from Deliverable d where d.teamId = :teamId and d.fileKey is not null order by d.id")
    List<String> findFileKeysByTeamId(@Param("teamId") Long teamId);
}
