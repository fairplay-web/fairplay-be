package com.fairplay.rag.service;

import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.deliverable.storage.PreparedFile;
import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.dto.RagQuestionResponse;
import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.repository.RagChunkRepository;
import com.pgvector.PGvector;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 합성 자료의 검색·생성 품질을 측정한다. HTTP·세션·워커 검증을 대신하지 않는다. */
public class KoreanRagQuality {
    private static final String DATABASE = "fairplay_rag_korean_quality_121_20261025";
    private static final UUID MEMBER = UUID.fromString("e3a275b6-b5c8-4a92-8cf1-aab121000001");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final Path fixtures;
    private final Path output;
    private final JdbcTemplate database;
    private final RagPrompt prompt = new RagPrompt(JSON);
    private final OpenAiRagClient client;

    private KoreanRagQuality(Path fixtures, Path output) throws Exception {
        this.fixtures = fixtures;
        this.output = output;
        Files.createDirectories(output);
        database =
                new JdbcTemplate(
                        new DriverManagerDataSource(
                                "jdbc:postgresql://localhost:5432/" + DATABASE,
                                System.getProperty("user.name"),
                                ""));
        if (!DATABASE.equals(database.queryForObject("SELECT current_database()", String.class)))
            throw new IllegalStateException("전용 로컬 검증 DB만 사용합니다.");
        var properties = new RagProperties();
        properties.setEnabled(true);
        properties.setOpenaiApiKey(System.getenv("OPENAI_API_KEY"));
        if (!properties.isAvailable()) throw new IllegalStateException("API 키가 필요합니다.");
        client = new OpenAiRagClient(properties, prompt);
    }

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 3)
            throw new IllegalArgumentException("fixtures output index|search|generate");
        var verification = new KoreanRagQuality(Path.of(arguments[0]), Path.of(arguments[1]));
        switch (arguments[2]) {
            case "index" -> verification.index();
            case "search" -> verification.search();
            case "generate" -> verification.generate();
            default -> throw new IllegalArgumentException("알 수 없는 검증 단계입니다.");
        }
    }

    private void index() throws Exception {
        requireNew("chunks.json");
        int tables =
                database.queryForObject(
                        "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'"
                            + " AND table_name IN"
                            + " ('deliverables','rag_chunks','rag_document_indexes','team_memberships')",
                        Integer.class);
        if (tables != 0) throw new IllegalStateException("비어 있는 전용 DB가 필요합니다.");
        database.execute(
                "CREATE TABLE deliverables(id bigint primary key,team_id bigint,version"
                    + " bigint,title text,type text)");
        database.execute("CREATE TABLE team_memberships(team_id bigint,user_id uuid,status text)");
        database.execute(
                "CREATE TABLE rag_document_indexes(deliverable_id bigint primary key,source_version"
                    + " bigint,status text)");
        database.execute(
                "CREATE TABLE rag_chunks(id bigint generated always as identity primary"
                    + " key,deliverable_id bigint,source_version bigint,ordinal integer,content"
                    + " text,heading_path jsonb,start_line integer,end_line integer,embedding"
                    + " public.vector(512))");
        var files = new LocalFileStore(output.resolve("files").toString());
        var reader = new RagDocumentReader(files);
        var repository = new RagChunkRepository(database, JSON);
        var chunks = new ArrayList<Map<String, Object>>();
        var embeddingTexts = new ArrayList<String>();
        var byDocument = new LinkedHashMap<Long, List<RagDocumentReader.Chunk>>();
        var teams = new LinkedHashSet<Long>();
        for (var document : read("corpus.json")) {
            long id = document.path("id").asLong();
            long teamId = document.path("teamId").asLong();
            teams.add(teamId);
            String title = document.path("title").asString();
            String format = document.path("format").asString();
            String content = document.path("content").asString();
            PreparedFile file = null;
            if (!format.equals("TEXT")) {
                byte[] bytes =
                        ("\uFEFF" + content.replace("\n", "\r\n")).getBytes(StandardCharsets.UTF_8);
                String key =
                        "originals/"
                                + UUID.nameUUIDFromBytes(
                                        ("korean-" + id).getBytes(StandardCharsets.UTF_8));
                files.write(key, bytes);
                file =
                        new PreparedFile(
                                key,
                                id + "." + format.toLowerCase(java.util.Locale.ROOT),
                                "text/plain",
                                (long) bytes.length);
            }
            var type = format.equals("TEXT") ? DeliverableType.TEXT : DeliverableType.FILE;
            var source =
                    new Deliverable(
                            teamId,
                            null,
                            MEMBER,
                            title,
                            null,
                            DeliverableCategory.OTHER,
                            type,
                            type == DeliverableType.TEXT ? content : null,
                            file,
                            LocalDateTime.of(2026, 10, 25, 0, 0));
            if (!reader.readNormalizedText(source).equals(content))
                throw new IllegalStateException("정규화 원문이 합성 자료와 다릅니다.");
            var documentChunks = reader.read(source);
            byDocument.put(id, documentChunks);
            database.update(
                    "INSERT INTO deliverables VALUES(?,?,0,?,?)", id, teamId, title, type.name());
            database.update("INSERT INTO rag_document_indexes VALUES(?,0,'PREPARING')", id);
            for (int ordinal = 0; ordinal < documentChunks.size(); ordinal++) {
                var chunk = documentChunks.get(ordinal);
                String embeddingText = RagEmbeddingText.format(title, chunk);
                embeddingTexts.add(embeddingText);
                chunks.add(
                        Map.of(
                                "documentId",
                                id,
                                "teamId",
                                teamId,
                                "ordinal",
                                ordinal,
                                "chunk",
                                chunk,
                                "embeddingText",
                                embeddingText));
            }
        }
        for (long teamId : teams)
            database.update("INSERT INTO team_memberships VALUES(?,?,'APPROVED')", teamId, MEMBER);
        write("chunks.json", chunks);
        var embeddings = embedBatches(embeddingTexts, "document-embeddings.json");
        int offset = 0;
        for (var entry : byDocument.entrySet()) {
            int size = entry.getValue().size();
            repository.saveVersionChunks(
                    entry.getKey(), 0, entry.getValue(), embeddings.subList(offset, offset + size));
            database.update(
                    "UPDATE rag_document_indexes SET status='READY' WHERE deliverable_id=?",
                    entry.getKey());
            offset += size;
        }
        System.out.println("INDEX documents=" + byDocument.size() + " chunks=" + chunks.size());
    }

    private void search() throws Exception {
        requireNew("retrieval.json");
        var cases = read("cases.json");
        var questions = new ArrayList<String>();
        for (var testCase : cases) questions.add(testCase.path("question").asString());
        var embeddings = embedBatches(questions, "question-embeddings.json");
        var repository = new RagChunkRepository(database, JSON);
        var rows = new ArrayList<Map<String, Object>>();
        int index = 0;
        for (var testCase : cases) {
            long started = System.nanoTime();
            long teamId = testCase.path("teamId").asLong();
            float[] embedding = embeddings.get(index++);
            List<RagSource> sources =
                    repository.searchCurrentSources(
                            teamId, MEMBER, testCase.path("question").asString(), embedding);
            var row = new LinkedHashMap<String, Object>();
            row.put("case", testCase);
            row.put("sources", sources);
            row.put("searchElapsedMs", (System.nanoTime() - started) / 1_000_000);
            row.put(
                    "vectorRanking",
                    database.queryForList(
                            """
                            SELECT d.id AS deliverable_id,c.ordinal,c.start_line,c.end_line,c.content,
                                   c.embedding OPERATOR(public.<=>) ?::public.vector AS distance
                            FROM rag_chunks c JOIN deliverables d ON d.id=c.deliverable_id AND d.version=c.source_version
                            JOIN rag_document_indexes i ON i.deliverable_id=d.id AND i.source_version=d.version AND i.status='READY'
                            WHERE d.team_id=? ORDER BY distance,d.id,c.ordinal
                            """,
                            new PGvector(embedding).toString(),
                            teamId));
            if (!sources.isEmpty())
                row.put("input", prompt.prepare(testCase.path("question").asString(), sources));
            rows.add(row);
            System.out.println(
                    "SEARCH " + testCase.path("id").asString() + " candidates=" + sources.size());
        }
        write("retrieval.json", rows);
    }

    private void generate() throws Exception {
        requireNew("answers.jsonl");
        var validator = new RagAnswerValidator(JSON);
        for (var retrieval : JSON.readTree(Files.readString(output.resolve("retrieval.json")))) {
            var row = new LinkedHashMap<String, Object>();
            var testCase = retrieval.path("case");
            row.put("id", testCase.path("id").asString());
            long started = System.nanoTime();
            try {
                var sources =
                        Arrays.asList(
                                JSON.treeToValue(retrieval.path("sources"), RagSource[].class));
                if (sources.isEmpty()) {
                    row.put("generationCalled", false);
                    row.put(
                            "response",
                            RagQuestionResponse.unavailable(
                                    testCase.path("teamId").asLong(), "NO_RELEVANT_SOURCES"));
                } else {
                    var input = prompt.prepare(testCase.path("question").asString(), sources);
                    row.put("generationCalled", true);
                    row.put("input", input.body());
                    String raw = client.answer(input.body(), OpenAiRagClient.GENERATION_TIMEOUT);
                    row.put("raw", raw);
                    row.put(
                            "response",
                            validator.validate(
                                    testCase.path("teamId").asLong(), raw, input.sourcesById()));
                }
                row.put("contractValid", true);
            } catch (RuntimeException failure) {
                row.put("contractValid", false);
                row.put("failureClass", failure.getClass().getSimpleName());
            }
            row.put("elapsedMs", (System.nanoTime() - started) / 1_000_000);
            Files.writeString(
                    output.resolve("answers.jsonl"),
                    JSON.writeValueAsString(row) + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
            System.out.println("ANSWER " + row.get("id") + " valid=" + row.get("contractValid"));
        }
    }

    private List<float[]> embedBatches(List<String> texts, String filename) throws Exception {
        requireNew(filename);
        var embeddings = new ArrayList<float[]>();
        for (int start = 0; start < texts.size(); ) {
            var batch = new ArrayList<String>();
            int bytes = 0;
            while (start < texts.size() && batch.size() < 16) {
                String text = texts.get(start);
                int size = text.getBytes(StandardCharsets.UTF_8).length;
                if (size > 32 * 1024) throw new IllegalStateException("임베딩 입력 상한 초과");
                if (bytes + size > 32 * 1024) break;
                batch.add(text);
                bytes += size;
                start++;
            }
            embeddings.addAll(client.embed(batch, OpenAiRagClient.EMBEDDING_TIMEOUT));
            write(filename, embeddings);
        }
        return embeddings;
    }

    private JsonNode read(String filename) throws Exception {
        return JSON.readTree(Files.readString(fixtures.resolve(filename)));
    }

    private void requireNew(String filename) {
        if (Files.exists(output.resolve(filename)))
            throw new IllegalStateException("기존 실행 보존: " + filename);
    }

    private void write(String filename, Object value) throws Exception {
        Files.writeString(output.resolve(filename), JSON.writeValueAsString(value));
    }
}
