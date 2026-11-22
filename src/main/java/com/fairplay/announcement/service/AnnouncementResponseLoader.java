package com.fairplay.announcement.service;

import com.fairplay.announcement.dto.response.AnnouncementAttachmentResponse;
import com.fairplay.announcement.dto.response.AnnouncementResponse;
import com.fairplay.announcement.entity.Announcement;
import com.fairplay.announcement.entity.AnnouncementAttachment;
import com.fairplay.announcement.repository.AnnouncementAttachmentRepository;
import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.common.api.ApiException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AnnouncementResponseLoader {
    private final AnnouncementAttachmentRepository announcementAttachmentRepository;
    private final UserRepository userRepository;

    List<AnnouncementResponse> loadAll(List<Announcement> announcements) {
        if (announcements.isEmpty()) {
            return List.of();
        }
        Map<UUID, String> authorNamesByUserId = userRepository.findAllById(announcements.stream()
                        .map(Announcement::getAuthorId).distinct().toList()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
        Map<Long, List<AnnouncementAttachmentResponse>> attachmentsByAnnouncementId = announcementAttachmentRepository
                .findByAnnouncementIdInOrderByIdAsc(announcements.stream().map(Announcement::getId).toList()).stream()
                .collect(Collectors.groupingBy(AnnouncementAttachment::getAnnouncementId,
                        Collectors.mapping(AnnouncementAttachmentResponse::from, Collectors.toList())));
        return announcements.stream().map(announcement -> AnnouncementResponse.from(announcement,
                authorNamesByUserId.get(announcement.getAuthorId()),
                attachmentsByAnnouncementId.getOrDefault(announcement.getId(), List.of()))).toList();
    }

    AnnouncementResponse load(Announcement announcement) {
        String authorName = userRepository.findById(announcement.getAuthorId()).map(User::getName)
                .orElseThrow(ApiException::forbidden);
        return AnnouncementResponse.from(announcement, authorName, announcementAttachmentRepository
                .findByAnnouncementIdOrderByIdAsc(announcement.getId()).stream()
                .map(AnnouncementAttachmentResponse::from).toList());
    }
}
