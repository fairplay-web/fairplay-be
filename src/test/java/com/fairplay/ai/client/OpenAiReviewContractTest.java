package com.fairplay.ai.client;

import com.fairplay.ai.config.AiReviewProperties;
import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import com.fairplay.deliverable.entity.DeliverableType;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;

class OpenAiReviewContractTest {
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private HttpServer server;
    private java.util.concurrent.ExecutorService serverExecutor;
    private OpenAiReviewClient client;
    private final AtomicReference<JsonNode> received = new AtomicReference<>();
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> response = new AtomicReference<>();
    private int responseStatus = 200;
    private long delayMillis;

    @BeforeEach
    void startServer() throws Exception {
        response.set(envelope("{\"status\":\"COMPLETED\",\"summary\":\"자료 확인\",\"strengths\":[],\"findings\":[],\"limitations\":[],\"failureCode\":null,\"failureDeliverableId\":null}"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.createContext("/v1/responses", exchange -> {
            requests.incrementAndGet();
            received.set(jsonMapper.readTree(exchange.getRequestBody()));
            try {
                if (delayMillis > 0) Thread.sleep(delayMillis);
                byte[] body = response.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(responseStatus, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        server.start();
        var settings = new AiReviewProperties(); settings.setOpenaiApiKey("test-key");
        client = new OpenAiReviewClient(settings, jsonMapper, HttpClient.newHttpClient(), URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/responses"));
    }

    @AfterEach void stopServer() { server.stop(0); serverExecutor.shutdownNow(); }

    @Test @DisplayName("Responses 요청은 작업 제목·설명과 TEXT 및 지원 FILE 원본을 구조화 검토 입력으로 전달한다")
    void transmitsOriginalFilesAndStructuredOutput() throws Exception {
        List<ReviewInput.Source> sources = new ArrayList<>();
        sources.add(new ReviewInput.Source(1L, "검토 자료", 2L, DeliverableType.TEXT, "텍스트 원문", null, null, null));
        List<String> formats = List.of("txt", "md", "pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx");
        for (int index = 0; index < formats.size(); index++) sources.add(new ReviewInput.Source((long) index + 2, "검토 자료", 2L, DeliverableType.FILE, null,
                "deliverable-" + (index + 2) + "." + formats.get(index), "application/octet-stream", new byte[]{1, 2, (byte) index}));
        String output = client.review(new ReviewInput("제목", "설명", sources), Duration.ofSeconds(5));
        assertThat(jsonMapper.readTree(output).get("status").asText()).isEqualTo("COMPLETED");
        JsonNode request = received.get();
        assertThat(request.get("model").asText()).isEqualTo("gpt-6-luna");
        assertThat(request.get("store").asBoolean()).isFalse();
        assertThat(request.at("/text/format/type").asText()).isEqualTo("json_schema");
        assertThat(request.at("/text/format/strict").asBoolean()).isTrue();
        JsonNode findingsSchema = request.at("/text/format/schema/properties/findings/items");
        assertThat(findingsSchema.get("required")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("type", "title", "description", "action", "requirementQuote", "references");
        assertThat(findingsSchema.at("/properties/type/enum")).extracting(JsonNode::asText)
                .containsExactly("ISSUE", "SUGGESTION", "QUESTION");
        assertThat(jsonMapper.readTree(request.at("/input/0/content/0/text").asText()).get("task").properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder("title", "description");
        List<JsonNode> files = new ArrayList<>();
        for (JsonNode content : request.at("/input/0/content")) if (content.path("type").asText().equals("input_file")) files.add(content);
        assertThat(files).hasSize(formats.size());
        for (int index = 0; index < files.size(); index++) {
            JsonNode file = files.get(index);
            String data = file.get("file_data").asText();
            assertThat(Base64.getDecoder().decode(data.substring(data.indexOf(',') + 1))).isEqualTo(sources.get(index + 1).bytes());
            assertThat(file.get("filename").asText()).isEqualTo(sources.get(index + 1).filename());
            if (file.get("filename").asText().endsWith(".pdf")) assertThat(file.get("detail").asText()).isEqualTo("low");
        }
    }

    @Test @DisplayName("제공자 실패는 자동 재호출 없이 기술 실패로 반환한다")
    void upstreamFailureIsNotRetried() {
        responseStatus = 429; response.set("{\"error\":{\"message\":\"일시적인 제한\"}}");
        assertThatThrownBy(() -> client.review(input(), Duration.ofSeconds(5))).isInstanceOf(ReviewFailure.class)
                .extracting(failure -> ((ReviewFailure) failure).getCode()).isEqualTo(FailureCode.UPSTREAM_UNAVAILABLE);
        assertThat(requests.get()).isEqualTo(1);
    }

    @Test @DisplayName("미완료·거절·다중 출력은 유효한 검토 결과로 반환하지 않는다")
    void rejectsIncompleteAndRefusedOutput() throws Exception {
        for (String body : List.of("{\"status\":\"incomplete\",\"output\":[]}",
                jsonMapper.writeValueAsString(Map.of("status", "completed", "output", List.of(Map.of("type", "message", "role", "assistant",
                        "content", List.of(Map.of("type", "refusal", "refusal", "거절")))))),
                jsonMapper.writeValueAsString(Map.of("status", "completed", "output", List.of(Map.of("type", "message", "role", "assistant",
                        "content", List.of(Map.of("type", "output_text", "text", "{}"), Map.of("type", "output_text", "text", "{}")))))))) {
            response.set(body);
            assertThatThrownBy(() -> client.review(input(), Duration.ofSeconds(5))).isInstanceOf(ReviewFailure.class)
                    .extracting(failure -> ((ReviewFailure) failure).getCode()).isEqualTo(FailureCode.INVALID_REVIEW_RESPONSE);
        }
    }

    @Test @DisplayName("모델 호출이 기한을 넘으면 실패로 종료한다")
    void boundsProviderRequestTime() {
        delayMillis = 2000;
        assertThatThrownBy(() -> client.review(input(), Duration.ofMillis(150))).isInstanceOf(ReviewFailure.class)
                .extracting(failure -> ((ReviewFailure) failure).getCode()).isEqualTo(FailureCode.REVIEW_TIMEOUT);
    }

    private ReviewInput input() { return new ReviewInput("제목", "설명", List.of(new ReviewInput.Source(1L, "검토 자료", 2L, DeliverableType.TEXT, "원문", null, null, null))); }
    private String envelope(String output) throws Exception {
        return jsonMapper.writeValueAsString(Map.of("status", "completed", "output", List.of(Map.of("type", "message", "role", "assistant", "content", List.of(Map.of("type", "output_text", "text", output))))));
    }
}
