package com.fairplay.rag.dto;

import com.fairplay.common.api.ApiException;
import com.fasterxml.jackson.annotation.JsonSetter;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import lombok.Getter;
import lombok.NoArgsConstructor;

import tools.jackson.databind.JsonNode;

@Getter
@NoArgsConstructor
public class RagQuestionRequest {
    private static final int MAX_QUESTION_CHARACTERS = 1000;

    @NotBlank
    @Size(max = MAX_QUESTION_CHARACTERS)
    private String question;

    @JsonSetter("question")
    public void setQuestion(JsonNode question) {
        if (question == null || !question.isString()) throw ApiException.invalidRequest();
        this.question = question.asText().strip();
    }
}
