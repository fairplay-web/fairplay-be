package com.fairplay.rag.dto;

import com.fairplay.common.api.ApiException;
import com.fasterxml.jackson.annotation.JsonSetter;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.ArrayList;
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
    public void setHistory(JsonNode history) {
        if (history == null || !history.isArray() || history.size() > 6 || history.size() % 2 != 0) {
            throw ApiException.invalidRequest();
        }
        var messages = new ArrayList<Message>();
        int characters = 0;
        for (int index = 0; index < history.size(); index++) {
            JsonNode message = history.get(index);
            if (!message.isObject() || !message.path("role").isString() || !message.path("content").isString()) {
                throw ApiException.invalidRequest();
            }
            Role expectedRole = index % 2 == 0 ? Role.USER : Role.ASSISTANT;
            if (!message.path("role").asString().equals(expectedRole.name())) throw ApiException.invalidRequest();
            String content = message.path("content").asString();
            characters += content.length();
            if (content.isBlank() || characters > 6000) throw ApiException.invalidRequest();
            messages.add(new Message(expectedRole, content));
        }
        this.history = List.copyOf(messages);
    }

    @JsonSetter("question")
    public void setQuestion(JsonNode question) {
        if (question == null || !question.isString()) throw ApiException.invalidRequest();
        this.question = question.asText().strip();
    }
}
