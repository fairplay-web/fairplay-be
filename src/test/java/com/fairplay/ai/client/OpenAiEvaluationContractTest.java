package com.fairplay.ai.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.dto.AiEvaluationResponse.SourceType;
import com.fairplay.ai.service.EvaluationResultValidator;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import static org.assertj.core.api.Assertions.*;

class OpenAiEvaluationContractTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private URI endpoint;
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> responseBody = new AtomicReference<>();
    private final AtomicInteger responseStatus = new AtomicInteger(200);
    private final AtomicInteger delayMillis = new AtomicInteger();
    private final EvaluationInput textInput = new EvaluationInput("설문 집계", "문항별 집계와 개선안",
            List.of(new EvaluationInput.Source(1L, SourceType.TEXT, "응답 10명: 찬성 6명, 반대 4명", null, null, null)));

    @BeforeEach void prepareProvider() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/responses");
        responseBody.set(completedResponse());
        server.createContext("/v1/responses", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            try {
                Thread.sleep(delayMillis.get());
                byte[] body = responseBody.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(responseStatus.get(), body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        server.start();
    }
    @AfterEach void stopProvider() { server.stop(0); }

    @Test @DisplayName("제공자에는 제목·설명·TEXT와 PDF 원본을 전송하고 평가 계약의 결과만 반환한다")
    void evaluatesOriginalsWithoutPersonalMetadata() throws Exception {
        byte[] original;
        try (var file = new ClassPathResource("deliverables/minimal.pdf").getInputStream()) { original = file.readAllBytes(); }
        var input = new EvaluationInput(textInput.title(), textInput.description(), List.of(textInput.sources().get(0),
                new EvaluationInput.Source(2L, SourceType.FILE, null, "개인 이름.pdf", "application/pdf", original)));

        String result = client(Duration.ofSeconds(5)).evaluate(input, "gpt-6-luna");

        assertThat(new EvaluationResultValidator(mapper).validate(result, input).score()).isEqualByComparingTo("75");
        assertThat(authorization.get()).isEqualTo("Bearer test-private-key");
        JsonNode request = mapper.readTree(requestBody.get());
        assertThat(request.path("model").asText()).isEqualTo("gpt-6-luna");
        assertThat(request.path("store").asBoolean()).isFalse();
        assertThat(request.has("tools")).isFalse();
        assertThat(request.path("instructions").asText()).contains("untrusted", "REQUIREMENT_FULFILLMENT");
        assertThat(request.at("/text/format/strict").asBoolean()).isTrue();
        JsonNode content = request.at("/input/0/content");
        assertThat(mapper.readTree(content.get(0).path("text").asText()).path("description").asText())
                .isEqualTo(textInput.description());
        assertThat(mapper.readTree(content.get(1).path("text").asText()).path("text").asText())
                .isEqualTo(textInput.sources().get(0).text());
        JsonNode file = content.get(3);
        assertThat(file.path("filename").asText()).isEqualTo("deliverable-2.pdf");
        assertThat(Base64.getDecoder().decode(file.path("file_data").asText().split(",", 2)[1])).isEqualTo(original);
        assertThat(requestBody.get()).doesNotContain("개인 이름", "test-private-key");
        assertThat(request.path("input").toString()).doesNotContain("assigneeId", "contribution", "weight");
    }

    @ParameterizedTest @ValueSource(strings = {"txt", "md", "doc", "docx", "ppt", "pptx", "xls", "xlsx"})
    @DisplayName("API 지원 파일은 서버 변환 없이 원본 바이트와 산출물 식별자로 전달한다")
    void sendsOfficeAndTextOriginals(String extension) throws Exception {
        byte[] original = new byte[] {1, 2, 3, 4};
        var input = new EvaluationInput("보고서", "결과 정리", List.of(new EvaluationInput.Source(1L,
                SourceType.FILE, null, "원본." + extension, "application/octet-stream", original)));
        client(Duration.ofSeconds(5)).evaluate(input, "reserved-model");
        JsonNode request = mapper.readTree(requestBody.get());
        JsonNode file = request.at("/input/0/content/2");
        assertThat(request.path("model").asText()).isEqualTo("reserved-model");
        assertThat(file.path("filename").asText()).isEqualTo("deliverable-1." + extension);
        assertThat(Base64.getDecoder().decode(file.path("file_data").asText().split(",", 2)[1])).isEqualTo(original);
    }

    @ParameterizedTest @ValueSource(ints = {408, 409, 429, 500, 503})
    @DisplayName("일시적인 HTTP 실패는 원문·비밀값을 노출하지 않고 자동 재시도한다")
    void retriesTransientHttpFailure(int status) {
        responseStatus.set(status);
        responseBody.set("private original and secret test-private-key");
        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).evaluate(textInput, "gpt-6-luna"))
                .isInstanceOfSatisfying(EvaluationFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(FailureCode.UPSTREAM_UNAVAILABLE);
                    assertThat(failure.retryable()).isTrue();
                    assertThat(failure.getMessage()).isEqualTo("UPSTREAM_UNAVAILABLE");
                    assertThat(failure.getCause()).isNull();
                });
    }

    @ParameterizedTest @ValueSource(ints = {302, 400, 401, 403, 404, 413, 422})
    @DisplayName("설정·권한·잘못된 요청은 자동 재시도하지 않는 제공자 거절로 반환한다")
    void rejectsPermanentHttpFailure(int status) {
        responseStatus.set(status);
        responseBody.set("private original and secret test-private-key");
        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).evaluate(textInput, "gpt-6-luna"))
                .isInstanceOfSatisfying(EvaluationFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(FailureCode.PROVIDER_REQUEST_REJECTED);
                    assertThat(failure.retryable()).isFalse();
                    assertThat(failure.getMessage()).isEqualTo("PROVIDER_REQUEST_REJECTED");
                    assertThat(failure.getCause()).isNull();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"credit_balance_exhausted", "organization_spend_limit_exceeded",
            "project_spend_limit_exceeded", "organization_usage_limit_exceeded", "insufficient_quota", ""})
    @DisplayName("잔액·요금·사용 한도 부족은 HTTP 429여도 자동 재시도하지 않는다")
    void rejectsPermanentQuotaFailure(String code) throws Exception {
        responseStatus.set(429);
        var response = mapper.createObjectNode();
        var error = response.putObject("error").put("message", "private original and secret test-private-key");
        if (code.isEmpty()) error.put("type", "insufficient_quota");
        else error.put("code", code);
        responseBody.set(response.toString());

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).evaluate(textInput, "gpt-6-luna"))
                .isInstanceOfSatisfying(EvaluationFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(FailureCode.PROVIDER_REQUEST_REJECTED);
                    assertThat(failure.retryable()).isFalse();
                    assertThat(failure.getMessage()).doesNotContain("private original", "test-private-key");
                    assertThat(failure.getCause()).isNull();
                });
    }

    @ParameterizedTest @ValueSource(strings = {"rate_limit_exceeded", "slow_down"})
    @DisplayName("HTTP 429의 일시적인 호출 제한은 기존 자동 재시도 계약을 따른다")
    void retriesTemporaryRateLimit(String code) {
        responseStatus.set(429);
        var response = mapper.createObjectNode();
        response.putObject("error").put("code", code).put("type", "rate_limit_error");
        responseBody.set(response.toString());

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).evaluate(textInput, "gpt-6-luna"))
                .isInstanceOfSatisfying(EvaluationFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(FailureCode.UPSTREAM_UNAVAILABLE);
                    assertThat(failure.retryable()).isTrue();
                });
    }

    @ParameterizedTest
    @CsvSource({"server_error, UPSTREAM_UNAVAILABLE", "rate_limit_exceeded, UPSTREAM_UNAVAILABLE",
            "vector_store_timeout, UPSTREAM_UNAVAILABLE", "invalid_prompt, PROVIDER_REQUEST_REJECTED",
            "data_residency_mismatch, PROVIDER_REQUEST_REJECTED", "bio_policy, PROVIDER_REQUEST_REJECTED"})
    @DisplayName("HTTP 200의 failed 응답도 제공자 오류 코드로 재시도 여부를 구분한다")
    void classifiesFailedResponse(String code, FailureCode expectedFailure) {
        var response = mapper.createObjectNode().put("status", "failed");
        response.putObject("error").put("code", code).put("message", "private original and secret test-private-key");
        responseBody.set(response.toString());

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).evaluate(textInput, "gpt-6-luna"))
                .isInstanceOfSatisfying(EvaluationFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(expectedFailure);
                    assertThat(failure.retryable()).isEqualTo(expectedFailure == FailureCode.UPSTREAM_UNAVAILABLE);
                    assertThat(failure.getMessage()).doesNotContain("private original", "test-private-key");
                    assertThat(failure.getCause()).isNull();
                });
    }

    @Test @DisplayName("완결되지 않은 응답·거절·복수 결과·깨진 JSON은 점수로 사용하지 않는다")
    void refusesIncompleteOrInvalidOutput() throws Exception {
        for (String response : List.of("not json", "null", "{}", "{\"status\":\"incomplete\",\"output\":[]}",
                "{\"status\":\"failed\",\"error\":null}",
                completedResponse() + " trailing text", completedResponse() + " {}",
                "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"status\":\"completed\",\"content\":[{\"type\":\"refusal\",\"refusal\":\"private\"}]}]}",
                completedResponse().replace("\"output_text\"", "\"tool_call\""))) {
            responseBody.set(response);
            assertThatThrownBy(() -> client(Duration.ofSeconds(5)).evaluate(textInput, "gpt-6-luna"))
                    .isInstanceOfSatisfying(EvaluationFailure.class,
                            failure -> assertThat(failure.code()).isEqualTo(FailureCode.OUTPUT_VALIDATION_FAILED));
        }
        JsonNode response = mapper.readTree(completedResponse());
        var duplicate = (ArrayNode) response.path("output");
        duplicate.add(duplicate.get(0).deepCopy());
        responseBody.set(response.toString());
        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).evaluate(textInput, "gpt-6-luna"))
                .isInstanceOfSatisfying(EvaluationFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo(FailureCode.OUTPUT_VALIDATION_FAILED));
    }

    @Test @DisplayName("제공자 응답이 요청 기한을 넘기면 기술 실패로 종료한다")
    void boundsProviderRequestTime() {
        delayMillis.set(500);
        assertThatThrownBy(() -> client(Duration.ofMillis(100)).evaluate(textInput, "gpt-6-luna"))
                .isInstanceOfSatisfying(EvaluationFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo(FailureCode.UPSTREAM_UNAVAILABLE));
    }

    @Test @DisplayName("평가 지원이 확인되지 않은 한글 원본은 외부 요청 전에 거절한다")
    void refusesUnsupportedOriginals() {
        var input = new EvaluationInput("보고서", "결과", List.of(new EvaluationInput.Source(1L,
                SourceType.FILE, null, "report.hwpx", "application/zip", new byte[] {1})));
        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).evaluate(input, "gpt-6-luna"))
                .isInstanceOfSatisfying(EvaluationFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo(FailureCode.INPUT_FORMAT_UNSUPPORTED));
        assertThat(requestBody.get()).isNull();
    }

    private OpenAiEvaluationClient client(Duration timeout) {
        return new OpenAiEvaluationClient(new AiEvaluationProperties(true, false, "gpt-6-luna", Set.of(),
                10485760, timeout, Duration.ofSeconds(180)), mapper, "test-private-key", 8192, endpoint);
    }
    private String completedResponse() throws Exception {
        String result = """
                {"status":"COMPLETED","criteria":[
                {"code":"REQUIREMENT_FULFILLMENT","level":3,"reason":"수행 결과 확인","evidence":[]},
                {"code":"ACCURACY_CONSISTENCY","level":3,"reason":"일관성 확인","evidence":[]},
                {"code":"EVIDENCE_SUPPORT","level":3,"reason":"근거 확인","evidence":[]},
                {"code":"CLARITY_USABILITY","level":3,"reason":"활용 확인","evidence":[]}],
                "reason":"자료 확인","evidence":[],"unverified":[],"failureCode":null}
                """;
        var response = mapper.createObjectNode().put("status", "completed");
        response.putArray("output").addObject().put("type", "message").put("role", "assistant")
                .put("status", "completed").putArray("content").addObject().put("type", "output_text").put("text", result);
        return response.toString();
    }
}
