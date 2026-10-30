package com.fairplay.announcement.repository;

import com.fairplay.announcement.entity.Announcement;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AnnouncementRepository extends JpaRepository<Announcement, Long> {
    @Query(value = "SELECT * FROM space_announcements WHERE space_id=:spaceId "
            + "ORDER BY pinned DESC,created_at DESC,id DESC LIMIT :size OFFSET :offset", nativeQuery = true)
    List<Announcement> findPage(@Param("spaceId") Long spaceId, @Param("size") int size, @Param("offset") long offset);

    long countBySpaceId(Long spaceId);

    @Query("select announcement.spaceId from Announcement announcement where announcement.id = :id")
    Optional<Long> findSpaceIdById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select announcement from Announcement announcement where announcement.id = :id")
    Optional<Announcement> findByIdForUpdate(@Param("id") Long id);
}
