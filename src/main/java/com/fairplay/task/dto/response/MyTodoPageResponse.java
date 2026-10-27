package com.fairplay.task.dto.response;

import java.util.List;

public record MyTodoPageResponse(List<MyTodoResponse> items, long totalCount) {
}
