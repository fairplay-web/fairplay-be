package com.fairplay.rag.controller;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.rag.dto.RagIndexStatusResponse;
import com.fairplay.rag.dto.RagQuestionRequest;
import com.fairplay.rag.dto.RagQuestionResponse;
import com.fairplay.rag.dto.RagSourceResponse;
import com.fairplay.rag.service.RagQuestionService;
import com.fairplay.rag.service.RagSourceService;

import jakarta.validation.Valid;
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

import java.security.Principal;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/teams/{teamId}/rag")
public class RagController {
    private final RagQuestionService ragQuestionService;
    private final RagSourceService ragSourceService;

    @GetMapping("/sources/{deliverableId}")
    public RagSourceResponse getSource(
            Principal principal,
            @Positive @PathVariable long teamId,
            @Positive @PathVariable long deliverableId,
            @PositiveOrZero @RequestParam long expectedVersion,
            @Positive @RequestParam(required = false) Integer pageNumber) {
        return ragSourceService.getSource(CurrentUser.id(principal), teamId, deliverableId, expectedVersion, pageNumber);
    }

    @PostMapping(value = "/questions", consumes = "application/json")
    public RagQuestionResponse ask(
            Principal principal,
            @Positive @PathVariable long teamId,
            @Valid @RequestBody RagQuestionRequest request) {
        return ragQuestionService.answer(CurrentUser.id(principal), teamId, request.getQuestion());
    }

    @GetMapping("/index-status")
    public RagIndexStatusResponse summarizeIndexStatus(
            Principal principal,
            @Positive @PathVariable long teamId,
            @PositiveOrZero @RequestParam(defaultValue = "0") int page,
            @Min(1) @Max(100) @RequestParam(defaultValue = "20") int size) {
        return ragQuestionService.status(CurrentUser.id(principal), teamId, page, size);
    }
}
