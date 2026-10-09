package com.fairplay.ai.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.dto.AiEvaluationResponse.SourceType;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;

@Slf4j
public class OpenAiEvaluationClient implements EvaluationClient {
    public static final Set<String> FILE_EXTENSIONS = Set.of("txt", "md", "pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx");
    private static final Set<String> PERMANENT_QUOTA_CODES = Set.of("credit_balance_exhausted", "insufficient_quota",
            "organization_spend_limit_exceeded", "project_spend_limit_exceeded", "organization_usage_limit_exceeded");
    private final AiEvaluationProperties properties;
    private final ObjectMapper mapper;
    private final String apiKey;
    private final int maxOutputTokens;
    private final URI endpoint;
    private final HttpClient http;
    private final String instructions;
    private final JsonNode responseSchema;

    public OpenAiEvaluationClient(AiEvaluationProperties properties, ObjectMapper mapper, String apiKey, int maxOutputTokens) {
        this(properties, mapper, apiKey, maxOutputTokens, URI.create("https://api.openai.com/v1/responses"));
    }

    OpenAiEvaluationClient(AiEvaluationProperties properties, ObjectMapper mapper, String apiKey,
            int maxOutputTokens, URI endpoint) {
        if (apiKey == null || apiKey.isBlank() || apiKey.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("AI 활성화에는 OPENAI_API_KEY 설정이 필요합니다.");
        }
        if (maxOutputTokens < 1024 || maxOutputTokens > 32768
                || !FILE_EXTENSIONS.containsAll(properties.supportedExtensions())) {
            throw new IllegalArgumentException("OpenAI 출력 한도·평가 가능 파일 형식을 확인해주세요.");
        }
        this.properties = properties;
        this.mapper = mapper.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.apiKey = apiKey;
        this.maxOutputTokens = maxOutputTokens;
        this.endpoint = endpoint;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        try (var prompt = new ClassPathResource("ai/task-quality.txt").getInputStream();
                var schema = new ClassPathResource("ai/task-quality-schema.json").getInputStream()) {
            instructions = new String(prompt.readAllBytes(), StandardCharsets.UTF_8);
            responseSchema = mapper.readTree(schema);
        } catch (IOException failure) {
            throw new IllegalStateException("AI 평가 프롬프트·응답 계약을 읽을 수 없습니다.");
        }
    }

    @Override
    public String evaluate(EvaluationInput input, String model) {
        try {
            String requestJson = mapper.writeValueAsString(request(input, model));
            HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(properties.requestTimeout())
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8)).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                log.warn("OpenAI evaluation request failed: httpStatus={}", response.statusCode());
                throw failure(classifyHttpFailure(response.statusCode(), response.body()));
            }
            return extractResult(mapper.readTree(response.body()));
        } catch (EvaluationFailure failure) { throw failure; }
        catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw failure(FailureCode.UPSTREAM_UNAVAILABLE);
        } catch (JsonProcessingException failure) {
            throw failure(FailureCode.OUTPUT_VALIDATION_FAILED);
        } catch (IOException failure) { throw failure(FailureCode.UPSTREAM_UNAVAILABLE); }
    }

    private FailureCode classifyHttpFailure(int statusCode, String responseBody) {
        if (statusCode == 429 && hasPermanentQuotaFailure(responseBody)) return FailureCode.PROVIDER_REQUEST_REJECTED;
        if (statusCode == 408 || statusCode == 409 || statusCode == 429 || (statusCode >= 500 && statusCode <= 599)) {
            return FailureCode.UPSTREAM_UNAVAILABLE;
        }
        return FailureCode.PROVIDER_REQUEST_REJECTED;
    }

    private boolean hasPermanentQuotaFailure(String responseBody) {
        try {
            JsonNode response = mapper.readTree(responseBody);
            if (response == null) return false;
            JsonNode error = response.path("error");
            return PERMANENT_QUOTA_CODES.contains(error.path("code").asText())
                    || error.path("type").asText().equals("insufficient_quota");
        } catch (JsonProcessingException invalidErrorBody) { return false; }
    }

    private FailureCode classifyResponseFailure(JsonNode response) {
        String errorCode = response.path("error").path("code").asText();
        if (errorCode.isBlank()) return FailureCode.OUTPUT_VALIDATION_FAILED;
        return switch (errorCode) {
            case "server_error", "rate_limit_exceeded", "vector_store_timeout" -> FailureCode.UPSTREAM_UNAVAILABLE;
            default -> FailureCode.PROVIDER_REQUEST_REJECTED;
        };
    }

    private ObjectNode request(EvaluationInput input, String model) {
        ObjectNode request = mapper.createObjectNode();
        request.put("model", model).put("instructions", instructions).put("store", false)
                .put("max_output_tokens", maxOutputTokens);
        request.putObject("reasoning").put("effort", "medium");
        ObjectNode format = request.putObject("text").putObject("format");
        format.put("type", "json_schema").put("name", "task_quality").put("strict", true)
                .set("schema", responseSchema);
        ArrayNode content = request.putArray("input").addObject().put("role", "user").putArray("content");
        ObjectNode task = mapper.createObjectNode().put("title", input.title()).put("description", input.description());
        addText(content, task.toString());
        for (EvaluationInput.Source source : input.sources()) {
            ObjectNode descriptor = mapper.createObjectNode().put("deliverableId", source.id())
                    .put("sourceType", source.type().name());
            if (source.type() == SourceType.TEXT) {
                descriptor.put("text", source.text());
                addText(content, descriptor.toString());
            } else {
                String extension = source.filename().substring(source.filename().lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
                if (!FILE_EXTENSIONS.contains(extension)) throw failure(FailureCode.INPUT_FORMAT_UNSUPPORTED);
                addText(content, descriptor.toString());
                ObjectNode file = content.addObject().put("type", "input_file")
                        .put("filename", "deliverable-" + source.id() + "." + extension)
                        .put("file_data", "data:" + source.contentType() + ";base64,"
                                + Base64.getEncoder().encodeToString(source.originalBytes()));
                if (extension.equals("pdf")) file.put("detail", "low");
            }
        }
        return request;
    }

    private void addText(ArrayNode content, String text) {
        content.addObject().put("type", "input_text").put("text", text);
    }

    private String extractResult(JsonNode response) {
        if (response == null) throw failure(FailureCode.OUTPUT_VALIDATION_FAILED);
        String status = response.path("status").asText();
        if (status.equals("failed")) throw failure(classifyResponseFailure(response));
        if (!status.equals("completed") || !response.path("output").isArray()) {
            throw failure(FailureCode.OUTPUT_VALIDATION_FAILED);
        }
        String result = null;
        for (JsonNode output : response.path("output")) {
            if (output.path("type").asText().equals("reasoning")) continue;
            if (!output.path("type").asText().equals("message")
                    || !output.path("role").asText().equals("assistant")
                    || !output.path("status").asText().equals("completed")
                    || !output.path("content").isArray()) throw failure(FailureCode.OUTPUT_VALIDATION_FAILED);
            for (JsonNode item : output.path("content")) {
                if (!item.path("type").asText().equals("output_text") || !item.path("text").isTextual()
                        || item.path("text").asText().isBlank() || result != null) {
                    throw failure(FailureCode.OUTPUT_VALIDATION_FAILED);
                }
                result = item.path("text").asText();
            }
        }
        if (result == null) throw failure(FailureCode.OUTPUT_VALIDATION_FAILED);
        return result;
    }

    private EvaluationFailure failure(FailureCode code) { return new EvaluationFailure(code); }
}
