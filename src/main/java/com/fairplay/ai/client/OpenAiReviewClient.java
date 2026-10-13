package com.fairplay.ai.client;

import com.fairplay.ai.config.AiReviewProperties;
import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class OpenAiReviewClient implements ReviewClient {
    private final AiReviewProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final URI endpoint;
    private final String instructions;
    private final JsonNode schema;

    @Autowired
    public OpenAiReviewClient(AiReviewProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
                URI.create("https://api.openai.com/v1/responses"));
    }

    public OpenAiReviewClient(AiReviewProperties properties, ObjectMapper objectMapper, HttpClient httpClient, URI endpoint) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.endpoint = endpoint;
        try (var prompt = new ClassPathResource("ai/task-review.txt").getInputStream();
             var schemaResource = new ClassPathResource("ai/task-review-schema.json").getInputStream()) {
            instructions = new String(prompt.readAllBytes(), StandardCharsets.UTF_8);
            schema = objectMapper.readTree(schemaResource);
        } catch (IOException failure) { throw new IllegalStateException("AI 검토 프롬프트·출력 형식을 읽지 못했습니다.", failure); }
    }

    @Override
    public String review(ReviewInput input, Duration timeout) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                    .header("Authorization", "Bearer " + properties.getOpenaiApiKey()).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(requestBody(input)), StandardCharsets.UTF_8)).build();
        } catch (JsonProcessingException failure) { throw new ReviewFailure(FailureCode.INVALID_REVIEW_RESPONSE, null, failure); }
        var responseFuture = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            HttpResponse<String> response = responseFuture.get(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
            if (response.statusCode() != 200) throw new ReviewFailure(FailureCode.UPSTREAM_UNAVAILABLE);
            return readOutput(response.body());
        } catch (TimeoutException failure) {
            responseFuture.cancel(true);
            throw new ReviewFailure(FailureCode.REVIEW_TIMEOUT, null, failure);
        } catch (InterruptedException failure) {
            responseFuture.cancel(true);
            Thread.currentThread().interrupt();
            throw new ReviewFailure(FailureCode.REVIEW_INTERRUPTED, null, failure);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof HttpTimeoutException) throw new ReviewFailure(FailureCode.REVIEW_TIMEOUT, null, failure.getCause());
            throw new ReviewFailure(FailureCode.UPSTREAM_UNAVAILABLE, null, failure.getCause());
        }
    }

    private Map<String, Object> requestBody(ReviewInput input) {
        List<Map<String, Object>> content = new ArrayList<>();
        content.add(Map.of("type", "input_text", "text", json(Map.of("task", Map.of("title", input.title(), "description", input.description())))));
        for (ReviewInput.Source source : input.sources()) {
            content.add(Map.of("type", "input_text", "text", json(Map.of("deliverableId", source.id(), "type", source.type().name()))));
            if (source.type() == DeliverableType.TEXT) {
                content.add(Map.of("type", "input_text", "text", json(Map.of("text", source.text()))));
            } else {
                Map<String, Object> file = new LinkedHashMap<>();
                file.put("type", "input_file");
                file.put("filename", source.filename());
                file.put("file_data", "data:" + source.contentType() + ";base64," + Base64.getEncoder().encodeToString(source.bytes()));
                if (source.filename().endsWith(".pdf")) file.put("detail", "low");
                content.add(file);
            }
        }
        return Map.of("model", properties.getModel(), "instructions", instructions, "store", false,
                "input", List.of(Map.of("role", "user", "content", content)),
                "reasoning", Map.of("effort", "medium"), "max_output_tokens", properties.getMaxOutputTokens(),
                "text", Map.of("format", Map.of("type", "json_schema", "name", "task_review", "strict", true, "schema", schema)));
    }

    private String json(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (JsonProcessingException failure) { throw new ReviewFailure(FailureCode.INVALID_REVIEW_RESPONSE, null, failure); }
    }

    private String readOutput(String body) {
        try {
            JsonNode response = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            if (!response.path("status").asText().equals("completed") || !response.path("output").isArray()) throw invalidResponse();
            String output = null;
            for (JsonNode item : response.path("output")) {
                if (!item.path("type").asText().equals("message")) continue;
                if (!item.path("role").asText().equals("assistant") || !item.path("content").isArray()) throw invalidResponse();
                for (JsonNode part : item.path("content")) {
                    if (!part.path("type").asText().equals("output_text") || !part.path("text").isTextual() || output != null) throw invalidResponse();
                    output = part.path("text").asText();
                }
            }
            if (output == null || output.isBlank()) throw invalidResponse();
            return output;
        } catch (JsonProcessingException failure) { throw new ReviewFailure(FailureCode.INVALID_REVIEW_RESPONSE, null, failure); }
    }
    private ReviewFailure invalidResponse() { return new ReviewFailure(FailureCode.INVALID_REVIEW_RESPONSE); }
}
