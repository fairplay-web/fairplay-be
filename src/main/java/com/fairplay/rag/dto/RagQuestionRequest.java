package com.fairplay.rag.dto;

import com.fairplay.common.api.ApiException;
import com.fasterxml.jackson.annotation.JsonSetter;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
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

    @Valid
    @NotNull
    @Size(max = 6)
    private List<@NotNull Message> history = List.of();

    public enum Role { USER, ASSISTANT }
    public record Message(@NotNull Role role, @NotBlank @Size(max = 6000) String content) {}

    @JsonSetter("history")
    public void setHistory(List<Message> history) {
        if (history == null || history.size() > 6) throw ApiException.invalidRequest();
        int characters = 0;
        for (int index = 0; index < history.size(); index++) {
            Message message = history.get(index);
            if (message == null || message.content() == null
                    || message.role() != (index % 2 == 0 ? Role.USER : Role.ASSISTANT)) throw ApiException.invalidRequest();
            characters += message.content().length();
        }
        if (history.size() % 2 != 0 || characters > 6000) throw ApiException.invalidRequest();
        this.history = List.copyOf(history);
    }

    @JsonSetter("question")
    public void setQuestion(JsonNode question) {
        if (question == null || !question.isString()) throw ApiException.invalidRequest();
        this.question = question.asText().strip();
    }
}
