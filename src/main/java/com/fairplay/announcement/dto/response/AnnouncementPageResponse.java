package com.fairplay.announcement.dto.response;

import java.util.List;

public record AnnouncementPageResponse(List<AnnouncementResponse> items, long totalCount) {
}
