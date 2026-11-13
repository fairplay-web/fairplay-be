package com.fairplay.rag;

import static org.assertj.core.api.Assertions.*;

import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.client.RagProviderFailure;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.service.RagPrompt;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

class OpenAiRagContractTest {
    final JsonMapper jsonMapper = JsonMapper.builder().build();
    HttpServer server;
    ExecutorService executor;
    OpenAiRagClient client;
    AtomicReference<String> embeddingResponse = new AtomicReference<>();
    AtomicReference<String> chatResponse = new AtomicReference<>();
    AtomicReference<JsonNode> receivedEmbedding = new AtomicReference<>();
    AtomicReference<JsonNode> receivedChat = new AtomicReference<>();
    AtomicInteger requests = new AtomicInteger();
    int responseStatus = 200;
    long delayMillis;
    long responseChunkDelayMillis;

    @BeforeEach
    void start() throws Exception {
        embeddingResponse.set(embeddings(List.of(result(0, 1))));
        chatResponse.set(chat("stop", "", "{\"answers\":[],\"unanswered\":[]}"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext(
                "/v1/",
                exchange -> {
                    requests.incrementAndGet();
                    boolean embedding = exchange.getRequestURI().getPath().endsWith("embeddings");
                    var request = jsonMapper.readTree(exchange.getRequestBody());
                    (embedding ? receivedEmbedding : receivedChat).set(request);
                    try {
                        if (delayMillis > 0) Thread.sleep(delayMillis);
                        String body =
                                responseStatus == 200
                                        ? (embedding ? embeddingResponse : chatResponse).get()
                                        : "{\"error\":{\"message\":\"provider"
                                                + " failure\",\"type\":\"server_error\"}}";
                        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.getResponseHeaders().set("Retry-After", "90");
                        exchange.sendResponseHeaders(responseStatus, responseChunkDelayMillis > 0 ? 0 : bytes.length);
                        if (responseChunkDelayMillis > 0) {
                            for (byte value : bytes) {
                                exchange.getResponseBody().write(value);
                                exchange.getResponseBody().flush();
                                Thread.sleep(responseChunkDelayMillis);
                            }
                        } else {
                            exchange.getResponseBody().write(bytes);
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } finally {
                        exchange.close();
                    }
                });
        server.start();
        var properties = new RagProperties();
        properties.setEnabled(true);
        properties.setOpenaiApiKey("test-key");
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        client = new OpenAiRagClient(properties, new RagPrompt(jsonMapper));
    }

    @Test
    @DisplayName("재순위화는 지정 지침과 엄격한 선택 응답 형식으로 호출한다")
    void rerankRequestContract() {
        chatResponse.set(chat("stop", "", "{\"groupIds\":[\"G1\"]}"));
        String schema = "{\"type\":\"object\",\"properties\":{\"groupIds\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"required\":[\"groupIds\"],\"additionalProperties\":false}";
        assertThat(client.rerank("후보 선택 지침", schema, "후보 본문", Duration.ofSeconds(2)))
                .isEqualTo("{\"groupIds\":[\"G1\"]}");
        var request = receivedChat.get();
        assertThat(request.path("messages").get(0).path("content").asString()).isEqualTo("후보 선택 지침");
        assertThat(request.path("response_format").path("json_schema").path("strict").asBoolean()).isTrue();
        assertThat(request.path("model").asString()).isEqualTo("gpt-6-luna");
        assertThat(request.path("store").asBoolean()).isFalse();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    @DisplayName("임베딩 요청은 고정 모델과 512차원을 사용하고 index로 입력 순서를 대응한다")
    void embeddingRequestAndIndexMapping() {
        embeddingResponse.set(embeddings(List.of(result(1, 2), result(0, 1))));
        var vectors = client.embed(List.of("첫 자료", "두 번째 자료"), Duration.ofSeconds(2));
        assertThat(vectors.getFirst()[0]).isEqualTo(1);
        assertThat(vectors.get(1)[0]).isEqualTo(2);
        assertThat(receivedEmbedding.get().path("model").asText())
                .isEqualTo("text-embedding-3-small");
        assertThat(receivedEmbedding.get().path("dimensions").asInt()).isEqualTo(512);
        assertThat(receivedEmbedding.get().path("input").size()).isEqualTo(2);
    }

    @Test
    @DisplayName("중복 index·차원 오류·영벡터·모델 불일치는 임베딩 실패다")
    void invalidEmbeddingsAreRejected() {
        for (String body :
                List.of(
                        embeddings(List.of(result(0, 1), result(0, 2))),
                        embeddings(
                                List.of(
                                        Map.of(
                                                "index",
                                                0,
                                                "object",
                                                "embedding",
                                                "embedding",
                                                List.of(1.0)))),
                        embeddings(List.of(result(0, 0))),
                        embeddings(List.of(result(0, 1)))
                                .replace("text-embedding-3-small", "other"))) {
            embeddingResponse.set(body);
            assertThatThrownBy(() -> client.embed(List.of("자료"), Duration.ofSeconds(2)))
                    .isInstanceOfSatisfying(
                            RagProviderFailure.class,
                            failure ->
                                    assertThat(failure.getKind())
                                            .isEqualTo(RagProviderFailure.Kind.INVALID_RESPONSE));
        }
    }

    @Test
    @DisplayName("질문 생성은 Chat Completions의 고정 모델·출력 제한·엄격한 JSON 형식을 사용한다")
    void structuredGenerationContract() {
        String answer =
                client.answer("{\"question\":\"예산?\",\"sources\":{}}", Duration.ofSeconds(2));
        assertThat(jsonMapper.readTree(answer).path("answers").isEmpty()).isTrue();
        JsonNode request = receivedChat.get();
        assertThat(request.path("model").asText()).isEqualTo("gpt-6-luna");
        assertThat(request.path("reasoning_effort").asText()).isEqualTo("none");
        assertThat(request.path("max_completion_tokens").asInt()).isEqualTo(1024);
        assertThat(request.path("store").asBoolean(true)).isFalse();
        assertThat(request.at("/response_format/json_schema/strict").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("잘린 출력과 거절·빈 응답은 답변으로 반환하지 않는다")
    void unfinishedAndRefusedGeneration() {
        for (String body :
                List.of(
                        chat("length", "", "{}"),
                        chat("stop", "refused", "{}"),
                        chat("stop", "", ""))) {
            chatResponse.set(body);
            assertThatThrownBy(() -> client.answer("질문", Duration.ofSeconds(2)))
                    .isInstanceOfSatisfying(
                            RagProviderFailure.class,
                            failure ->
                                    assertThat(failure.getKind())
                                            .isEqualTo(RagProviderFailure.Kind.INVALID_RESPONSE));
        }
    }

    @Test
    @DisplayName("503은 자동 호출을 반복하지 않고 인덱싱 재예약을 위한 지연을 제공한다")
    void upstreamFailureDoesNotRetryInsideSdk() {
        responseStatus = 503;
        assertThatThrownBy(() -> client.embed(List.of("자료"), Duration.ofSeconds(2)))
                .isInstanceOfSatisfying(
                        RagProviderFailure.class,
                        failure -> {
                            assertThat(failure.getKind())
                                    .isEqualTo(RagProviderFailure.Kind.UNAVAILABLE);
                            assertThat(failure.isRetryable()).isTrue();
                            assertThat(failure.getRetryAfter()).isEqualTo(Duration.ofSeconds(90));
                        });
        assertThat(requests.get()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 10})
    @DisplayName("응답 시간 초과는 기술 재시도 없이 시간 초과로 구분한다")
    void requestTimeout(long chunkDelayMillis) {
        responseChunkDelayMillis = chunkDelayMillis;
        delayMillis = chunkDelayMillis == 0 ? 300 : 0;
        assertThatThrownBy(() -> client.embed(List.of("자료"), Duration.ofMillis(50)))
                .isInstanceOfSatisfying(
                        RagProviderFailure.class,
                        failure -> {
                            assertThat(failure.getKind()).as("제공자 오류 원인: %s", failure.getCause())
                                    .isEqualTo(RagProviderFailure.Kind.TIMEOUT);
                            assertThat(failure.isRetryable()).isFalse();
                        });
    }

    private Map<String, Object> result(int index, float value) {
        var vector = new ArrayList<Float>(Collections.nCopies(512, 0f));
        vector.set(0, value);
        return Map.of("object", "embedding", "index", index, "embedding", vector);
    }

    private String embeddings(List<Map<String, Object>> results) {
        return jsonMapper.writeValueAsString(
                Map.of(
                        "object",
                        "list",
                        "model",
                        "text-embedding-3-small",
                        "data",
                        results,
                        "usage",
                        Map.of("prompt_tokens", 10, "total_tokens", 10)));
    }

    private String chat(String finish, String refusal, String content) {
        return jsonMapper.writeValueAsString(
                Map.of(
                        "id",
                        "chat-local",
                        "object",
                        "chat.completion",
                        "created",
                        1,
                        "model",
                        "gpt-6-luna",
                        "choices",
                        List.of(
                                Map.of(
                                        "index",
                                        0,
                                        "finish_reason",
                                        finish,
                                        "message",
                                        Map.of(
                                                "role",
                                                "assistant",
                                                "content",
                                                content,
                                                "refusal",
                                                refusal))),
                        "usage",
                        Map.of("prompt_tokens", 10, "completion_tokens", 10, "total_tokens", 20)));
    }
}
