package com.fairplay.verification;

import com.pgvector.PGvector;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatModel.ResponseFormat;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 합성 자료만 사용하는 별도 실행 도구. 서버와 일반 테스트에서는 실행하지 않는다. */
public final class SpringAiVerification {
    private static final int DIMENSIONS = 512;
    private static final String EMBEDDING_MODEL = "text-embedding-3-small";
    private static final String CHAT_MODEL = "gpt-6-luna";
    private static final String BUDGET = "전체 행사 예산은 30만 원입니다.";
    private final JsonMapper jsonMapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final OpenAiEmbeddingModel embeddingModel;
    private final ChatClient chatClient;
    private int embeddingRequests;
    private int chatRequests;
    private int inputTokens;
    private int outputTokens;
    private String stage = "initialization";

    private SpringAiVerification(String baseUrl, String apiKey) throws IOException {
        embeddingModel = OpenAiEmbeddingModel.builder().options(OpenAiEmbeddingOptions.builder()
                .baseUrl(baseUrl).apiKey(apiKey).model(EMBEDDING_MODEL).dimensions(DIMENSIONS)
                .timeout(Duration.ofSeconds(10)).maxRetries(0).build()).build();
        var chatModel = OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
                .baseUrl(baseUrl).apiKey(apiKey).model(CHAT_MODEL).reasoningEffort("none")
                .maxCompletionTokens(1024).store(false).maxRetries(0).timeout(Duration.ofSeconds(30))
                .responseFormat(ResponseFormat.builder().jsonSchema(resource("answer-schema.json"))
                        .strict(true).build()).build()).build();
        chatClient = ChatClient.builder(chatModel).defaultSystem(resource("answer-instructions.txt")).build();
    }

    public static void main(String[] arguments) throws Exception {
        boolean live = List.of(arguments).contains("--live");
        String databaseUrl = System.getenv().getOrDefault("RAG_VERIFY_DB_URL",
                "jdbc:postgresql://localhost:5432/fairplay_rag_practice");
        // 운영 DB를 잘못 지정한 경우 DDL 실행 전에 중단한다.
        require(databaseUrl.matches("jdbc:postgresql://(localhost|127\\.0\\.0\\.1)(:\\d+)?/fairplay_rag_[a-zA-Z0-9_]+"),
                "로컬 fairplay_rag_ 접두사의 전용 데이터베이스만 허용합니다.");
        var dataSource = new DriverManagerDataSource(databaseUrl,
                System.getenv().getOrDefault("RAG_VERIFY_DB_USERNAME", System.getProperty("user.name")),
                System.getenv().getOrDefault("RAG_VERIFY_DB_PASSWORD", ""));
        var jdbcTemplate = new JdbcTemplate(dataSource);
        require(jdbcTemplate.queryForObject("SELECT count(*) FROM pg_extension WHERE extname='vector'", Integer.class) == 1,
                "전용 데이터베이스에 pgvector 확장이 필요합니다.");
        try (var provider = live ? null : new VerificationProvider(DIMENSIONS, BUDGET)) {
            var verification = new SpringAiVerification(live ? "https://api.openai.com/v1" : provider.baseUrl(),
                    live ? apiKey() : "local-verification");
            try {
                verification.verify(jdbcTemplate, live);
            } catch (Exception failure) {
                verification.report(live, "failed", 0);
                throw failure;
            }
            if (!live) provider.verifyRequests();
        }
    }

    private void verify(JdbcTemplate jdbcTemplate, boolean live) throws IOException {
        String schema = "rag_verify_" + UUID.randomUUID().toString().replace("-", "");
        long startedAt = System.nanoTime();
        jdbcTemplate.execute("CREATE SCHEMA " + schema);
        try {
            jdbcTemplate.execute("CREATE TABLE " + schema + ".sources (id bigint PRIMARY KEY, team_id bigint NOT NULL, version bigint NOT NULL, status text NOT NULL)");
            jdbcTemplate.execute("CREATE TABLE " + schema + ".chunks (id uuid PRIMARY KEY, content text NOT NULL, metadata jsonb NOT NULL, embedding vector(512) NOT NULL)");
            List<String> texts = List.of(BUDGET, "홍보비는 5만 원입니다.",
                    "다른 팀의 행사 예산은 90만 원입니다.", "전체 행사 예산은 10만 원입니다.", "전체 행사 예산은 50만 원입니다.");
            stage = "document-embedding";
            List<float[]> vectors = embed(texts);
            // 외부 호출이 끝난 뒤만 저장한다. 4번은 현재 원문 version=2 / 청크 version=1이다.
            jdbcTemplate.update("INSERT INTO " + schema + ".sources VALUES (1, 1, 1, 'READY'), (2, 1, 1, 'READY'), (3, 2, 1, 'READY'), (4, 1, 2, 'READY'), (5, 1, 1, 'PREPARING')");
            for (int index = 0; index < texts.size(); index++) {
                String metadata = jsonMapper.writeValueAsString(Map.of("teamId", index == 2 ? 2 : 1,
                        "deliverableId", index + 1, "version", 1));
                jdbcTemplate.update("INSERT INTO " + schema + ".chunks VALUES (?, ?, ?::jsonb, ?)",
                        UUID.randomUUID(), texts.get(index), metadata, new PGvector(vectors.get(index)));
            }
            var store = PgVectorStore.builder(jdbcTemplate, embeddingModel).schemaName(schema)
                    .vectorTableName("chunks").dimensions(DIMENSIONS).initializeSchema(false).build();
            // metadata 필터는 작동하지만 원본 JOIN이 없어서 오래된 4번은 이 경로에서 제외되지 않는다.
            stage = "pgvector-metadata-search";
            embeddingRequests++;
            List<Document> metadataResults = store.similaritySearch(SearchRequest.builder()
                    .query("전체 행사 예산은 얼마인가요?").topK(10).similarityThresholdAll()
                    .filterExpression("teamId == 1").build());
            require(metadataResults.stream().noneMatch(document -> ((Number) document.getMetadata().get("teamId")).intValue() == 2),
                    "PgVectorStore 팀 필터 실패");
            require(metadataResults.stream().anyMatch(document -> ((Number) document.getMetadata().get("deliverableId")).intValue() == 4),
                    "PgVectorStore의 원본 버전 JOIN 부재를 재현하지 못했습니다.");
            require(metadataResults.stream().anyMatch(document -> ((Number) document.getMetadata().get("deliverableId")).intValue() == 5),
                    "PgVectorStore의 원본 준비 상태 JOIN 부재를 재현하지 못했습니다.");
            stage = "current-source-search";
            float[] questionVector = embed(List.of("전체 행사 예산은 얼마인가요?")).getFirst();
            List<Source> results = search(jdbcTemplate, schema, questionVector, 1, 1);
            require(results.size() == 1 && results.getFirst().deliverableId() == 1, "원본·팀·버전 필터와 top-k 검색 실패");
            var sources = Map.of("S1", results.getFirst().text());
            stage = "grounded-generation";
            Answer answer = answer("행사에 사용할 전체 예산은 얼마인가요?", sources);
            validate(answer, sources);
            require(answer.answerable() && answer.answer().contains("30"), "예산 근거 답변 실패");
            stage = "no-evidence-generation";
            Answer unknown = answer("학생회관 대관료는 얼마인가요?", sources);
            validate(unknown, sources);
            require(!unknown.answerable(), "근거 없는 질문의 유보 실패");
            jdbcTemplate.update("UPDATE " + schema + ".sources SET version=version+1 WHERE id IN (1,2)");
            require(search(jdbcTemplate, schema, questionVector, 1, 5).isEmpty(), "변경된 자료가 검색에서 제외되지 않았습니다.");
            jdbcTemplate.update("DELETE FROM " + schema + ".sources");
            require(search(jdbcTemplate, schema, questionVector, 1, 5).isEmpty(), "삭제된 자료가 검색에서 제외되지 않았습니다.");
            verifyInvalidAnswers(sources);
            stage = "completed";
            report(live, "passed", (System.nanoTime() - startedAt) / 1_000_000);
        } finally {
            jdbcTemplate.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private void report(boolean live, String result, long elapsedMs) throws IOException {
        var report = new LinkedHashMap<String, Object>();
        report.put("mode", live ? "live" : "local-http");
        report.put("result", result);
        report.put("stage", stage);
        report.put("dimensions", DIMENSIONS);
        report.put("embeddingRequestAttempts", embeddingRequests);
        report.put("chatRequestAttempts", chatRequests);
        report.put("explicitCallInputTokens", inputTokens);
        report.put("outputTokens", outputTokens);
        report.put("elapsedMs", elapsedMs);
        // PgVectorStore 자체의 질문 임베딩 토큰은 이 합계에 포함하지 않는다.
        report.put("usageScope", "explicit embedding calls and completed chat calls only");
        if (result.equals("passed")) {
            report.put("checks", List.of("embedding-index-dimensions", "pgvector-team-filter", "current-ready-source-before-top-k",
                    "grounded-answer", "no-evidence", "changed-source", "deleted-source", "invalid-citations"));
        }
        Path directory = Path.of("build/reports/rag-verification");
        Files.createDirectories(directory);
        String json = jsonMapper.writeValueAsString(report);
        Files.writeString(directory.resolve(live ? "live.json" : "local.json"), json);
        System.out.println(json);
    }

    private List<float[]> embed(List<String> texts) {
        embeddingRequests++;
        EmbeddingResponse response = embeddingModel.call(new EmbeddingRequest(texts, embeddingModel.getOptions()));
        require(EMBEDDING_MODEL.equals(response.getMetadata().getModel()), "임베딩 모델 불일치");
        require(response.getResults().size() == texts.size(), "임베딩 개수 불일치");
        var indexedVectors = new LinkedHashMap<Integer, float[]>();
        response.getResults().forEach(embedding -> {
            float[] vector = embedding.getOutput();
            require(embedding.getIndex() >= 0 && embedding.getIndex() < texts.size()
                    && !indexedVectors.containsKey(embedding.getIndex()), "임베딩 인덱스 중복·범위 오류");
            require(vector.length == DIMENSIONS, "임베딩 차원 불일치");
            double squaredSum = 0;
            for (float value : vector) { require(Float.isFinite(value), "유한하지 않은 벡터"); squaredSum += value * value; }
            require(squaredSum > 0, "영벡터는 검색할 수 없습니다.");
            indexedVectors.put(embedding.getIndex(), vector);
        });
        inputTokens += response.getMetadata().getUsage().getPromptTokens();
        return java.util.stream.IntStream.range(0, texts.size()).mapToObj(indexedVectors::get).toList();
    }

    private static List<Source> search(JdbcTemplate jdbcTemplate, String schema, float[] vector, long teamId, int limit) {
        return jdbcTemplate.query("""
                SELECT source.id, chunk.content
                FROM %s.chunks chunk JOIN %s.sources source
                  ON source.id=(chunk.metadata->>'deliverableId')::bigint
                 AND source.version=(chunk.metadata->>'version')::bigint
                 AND source.team_id=(chunk.metadata->>'teamId')::bigint
                WHERE source.team_id=? AND source.status='READY'
                ORDER BY chunk.embedding <=> ?, source.id LIMIT ?
                """.formatted(schema, schema), (result, rowNumber) -> new Source(result.getLong(1), result.getString(2)),
                teamId, new PGvector(vector), limit);
    }

    private Answer answer(String question, Map<String, String> sources) {
        chatRequests++;
        ChatResponse response = chatClient.prompt().user(jsonMapper.writeValueAsString(Map.of(
                "question", question, "sources", sources))).call().chatResponse();
        require(response != null && response.getResults().size() == 1
                && "stop".equalsIgnoreCase(response.getResult().getMetadata().getFinishReason())
                && response.getResult().getOutput().getMetadata().getOrDefault("refusal", "").toString().isBlank()
                && !response.getResult().getOutput().getText().isBlank(), "미완료·빈 모델 응답");
        inputTokens += response.getMetadata().getUsage().getPromptTokens();
        outputTokens += response.getMetadata().getUsage().getCompletionTokens();
        return jsonMapper.readValue(response.getResult().getOutput().getText(), Answer.class);
    }

    static void validate(Answer answer, Map<String, String> sources) {
        require(answer != null && answer.answerable() != null && answer.answer() != null && !answer.answer().isBlank()
                && answer.answer().length() <= 4000 && answer.references() != null && answer.references().size() <= 5
                && answer.limitations() != null && answer.limitations().size() <= 5, "답변 필수 값 누락·한도 초과");
        require(answer.answerable() != answer.references().isEmpty(), "근거 유무와 답변 가능 여부 불일치");
        require(answer.limitations().stream().allMatch(value -> value != null && !value.isBlank() && value.length() <= 500), "빈 한계 안내·한도 초과");
        require(answer.answerable() || (answer.answer().equals("등록된 자료에서 확인할 수 없습니다") && answer.limitations().isEmpty()),
                "답변 불가 표준 응답 불일치");
        var usedReferences = new HashSet<Reference>();
        for (Reference reference : answer.references()) {
            require(reference != null && sources.containsKey(reference.sourceId()) && reference.quote() != null
                    && !reference.quote().isBlank() && reference.quote().length() <= 300
                    && sources.get(reference.sourceId()).contains(reference.quote()) && usedReferences.add(reference),
                    "잘못된 출처·원문 인용·중복 근거");
        }
    }

    private static void verifyInvalidAnswers(Map<String, String> sources) {
        List<Answer> invalidAnswers = List.of(
                new Answer(true, "예산", List.of(new Reference("S9", BUDGET)), List.of()),
                new Answer(true, "예산", List.of(new Reference("S1", "예산은 300만 원입니다.")), List.of()),
                new Answer(true, "예산", List.of(), List.of()),
                new Answer(false, "확인 불가", List.of(new Reference("S1", BUDGET)), List.of()));
        for (Answer invalidAnswer : invalidAnswers) {
            boolean rejected = false;
            try { validate(invalidAnswer, sources); } catch (IllegalStateException expected) { rejected = true; }
            require(rejected, "잘못된 응답을 허용했습니다.");
        }
    }

    private static String apiKey() throws IOException {
        String apiKey = System.getenv("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            var properties = new Properties();
            try (InputStream input = Files.newInputStream(Path.of(".env"))) { properties.load(input); }
            apiKey = properties.getProperty("OPENAI_API_KEY", "").strip();
        }
        require(!apiKey.isBlank(), "실호출에 필요한 OPENAI_API_KEY가 없습니다.");
        return apiKey;
    }

    private static String resource(String name) throws IOException {
        try (InputStream input = SpringAiVerification.class.getResourceAsStream("/" + name)) {
            if (input == null) throw new IOException("검증 자료 없음: " + name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    record Source(long deliverableId, String text) { }
    public record Reference(String sourceId, String quote) { }
    public record Answer(Boolean answerable, String answer, List<Reference> references, List<String> limitations) { }
}
