package com.fairplay.announcement.repository;

import com.fairplay.announcement.entity.AnnouncementAttachment;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AnnouncementAttachmentRepository extends JpaRepository<AnnouncementAttachment, Long> {
    long countByAnnouncementId(Long announcementId);
    List<AnnouncementAttachment> findByAnnouncementIdOrderByIdAsc(Long announcementId);
    List<AnnouncementAttachment> findByAnnouncementIdInOrderByIdAsc(Collection<Long> announcementIds);
}
