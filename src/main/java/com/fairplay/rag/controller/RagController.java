package com.fairplay.rag.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.common.api.ApiException;
import com.fairplay.rag.dto.RagIndexStatusResponse;
import com.fairplay.rag.dto.RagQuestionResponse;
import com.fairplay.rag.service.RagQuestionService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.JsonNode;

import java.security.Principal;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/teams/{teamId}/rag")
public class RagController {
    private final RagQuestionService service;

    @PostMapping(value = "/questions", consumes = "application/json")
    public RagQuestionResponse ask(
            Principal principal, @Positive @PathVariable long teamId, @RequestBody JsonNode body) {
        if (!body.isObject() || !body.path("question").isString())
            throw ApiException.invalidRequest();
        String question = body.get("question").asText().strip();
        if (question.isBlank() || question.length() > 1000) throw ApiException.invalidRequest();
        return service.answer(CurrentUser.id(principal), teamId, question);
    }

    @GetMapping("/index-status")
    public RagIndexStatusResponse summarizeIndexStatus(
            Principal principal,
            @Positive @PathVariable long teamId,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Min(1) @Max(100) @RequestParam(defaultValue = "20") int size) {
        return service.status(CurrentUser.id(principal), teamId, page, size);
    }
}
