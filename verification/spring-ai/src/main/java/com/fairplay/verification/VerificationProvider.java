package com.fairplay.verification;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** OpenAI 비용 없이 공개 HTTP 입력·출력 계약을 확인하는 로컬 제공자. */
final class VerificationProvider implements AutoCloseable {
    private final HttpServer server;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final int dimensions;
    private final String budget;
    private final List<String> requestFailures = new ArrayList<>();
    private int embeddingRequests;
    private int chatRequests;

    VerificationProvider(int dimensions, String budget) throws IOException {
        this.dimensions = dimensions;
        this.budget = budget;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> respond(exchange, this::embedding));
        server.createContext("/v1/chat/completions", exchange -> respond(exchange, this::chat));
        server.start();
    }

    String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1"; }

    private Object embedding(JsonNode request) {
        embeddingRequests++;
        SpringAiVerification.require(request.path("model").asText().equals("text-embedding-3-small")
                && request.path("dimensions").asInt() == dimensions, "임베딩 모델·차원 요청 오류");
        var inputs = request.path("input");
        var results = new ArrayList<Map<String, Object>>();
        for (int index = 0; index < inputs.size(); index++) {
            String text = inputs.get(index).asText();
            var vector = new ArrayList<Float>(java.util.Collections.nCopies(dimensions, 0f));
            vector.set(0, text.contains("홍보") ? 0.1f : 1f);
            vector.set(1, text.contains("홍보") ? 1f : text.equals(budget) ? 0.2f : 0f);
            results.add(Map.of("object", "embedding", "index", index, "embedding", vector));
        }
        // 응답 순서가 요청 순서와 달라도 index로 원래 청크를 찾는 계약을 확인한다.
        java.util.Collections.reverse(results);
        return Map.of("object", "list", "model", "text-embedding-3-small", "data", results,
                "usage", Map.of("prompt_tokens", 20, "total_tokens", 20));
    }

    private Object chat(JsonNode request) {
        chatRequests++;
        SpringAiVerification.require(request.path("model").asText().equals("gpt-6-luna")
                && request.path("reasoning_effort").asText().equals("none")
                && !request.path("store").asBoolean(true)
                && request.path("max_completion_tokens").asInt() == 1024
                && request.path("response_format").path("type").asText().equals("json_schema")
                && request.path("response_format").path("json_schema").path("strict").asBoolean(),
                "모델·출력 한도·엄격한 JSON 스키마 요청 오류");
        String content = request.path("messages").toString();
        boolean answerable = !content.contains("학생회관");
        Object answer = Map.of("answerable", answerable,
                "answer", answerable ? "전체 행사 예산은 30만 원입니다." : "등록된 자료에서 확인할 수 없습니다",
                "references", answerable ? List.of(Map.of("sourceId", "S1", "quote", budget)) : List.of(),
                "limitations", List.of());
        return Map.of("id", "chatcmpl-local", "object", "chat.completion", "created", 1,
                "model", "gpt-6-luna", "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                        "message", Map.of("role", "assistant", "content", jsonMapper.writeValueAsString(answer)))),
                "usage", Map.of("prompt_tokens", 30, "completion_tokens", 10, "total_tokens", 40));
    }

    private void respond(HttpExchange exchange, java.util.function.Function<JsonNode, Object> response) throws IOException {
        byte[] body;
        int status = 200;
        try {
            SpringAiVerification.require(exchange.getRequestMethod().equals("POST"), "POST 요청 필요");
            body = jsonMapper.writeValueAsBytes(response.apply(jsonMapper.readTree(exchange.getRequestBody())));
        } catch (RuntimeException failure) {
            requestFailures.add(failure.getMessage());
            System.err.println("로컬 제공자 계약 실패: " + failure.getMessage());
            status = 400;
            body = "{\"error\":{\"message\":\"local contract failure\",\"type\":\"invalid_request_error\"}}".getBytes(StandardCharsets.UTF_8);
        }
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) { output.write(body); }
    }

    void verifyRequests() {
        SpringAiVerification.require(requestFailures.isEmpty(), "로컬 제공자 검증 실패: " + requestFailures);
        SpringAiVerification.require(embeddingRequests == 3 && chatRequests == 2, "예상하지 않은 중복·누락 호출");
    }

    @Override public void close() { server.stop(0); }
}
