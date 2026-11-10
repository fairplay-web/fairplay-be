package com.fairplay.rag.repository;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.rag.dto.RagIndexStatusResponse;
import com.fairplay.rag.dto.RagIndexStatusResponse.Item;
import com.fairplay.rag.dto.RagContentGroup;
import com.fairplay.rag.dto.RagKeywordTokens;
import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.entity.RagDocumentIndex.Status;
import com.fairplay.rag.service.RagDocumentReader.Chunk;
import com.fairplay.rag.service.RagDocumentReader.PageText;
import com.fairplay.rag.service.RagKoreanKeywords;
import com.pgvector.PGvector;

import lombok.RequiredArgsConstructor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class RagChunkRepository {
    private static final int MAX_SEARCH_CANDIDATES = 20;
    private static final int MAX_GROUP_SOURCES = 5;
    private static final Logger log = LoggerFactory.getLogger(RagChunkRepository.class);
    private static final double MAX_COSINE_DISTANCE = 0.7;
    private static final String CURRENT_INDEX_STATUS =
            """
            CASE WHEN d.type<>'TEXT' AND lower(d.original_filename) !~ '[.](txt|md|pdf|docx)$' THEN 'UNSUPPORTED'
                 WHEN i.source_version=d.version THEN i.status ELSE 'PREPARING' END
            """;
    private static final String TEAM_DELIVERABLES_JOIN =
            """
            FROM deliverables d
            LEFT JOIN rag_document_indexes i ON i.deliverable_id=d.id
            WHERE d.team_id=?
            """;
    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;
    private final RagKoreanKeywords koreanKeywords;

    public void deleteIndexedContent(long deliverableId) {
        jdbcTemplate.update("DELETE FROM rag_chunks WHERE deliverable_id=?", deliverableId);
        jdbcTemplate.update("DELETE FROM rag_pdf_pages WHERE deliverable_id=?", deliverableId);
        jdbcTemplate.update("DELETE FROM rag_docx_texts WHERE deliverable_id=?", deliverableId);
    }

    public void saveDocxText(long deliverableId, long sourceVersion, String content) {
        jdbcTemplate.update("""
                INSERT INTO rag_docx_texts (deliverable_id, source_version, content) VALUES (?, ?, ?)
                """, deliverableId, sourceVersion, content);
    }

    public Optional<String> findDocxText(long deliverableId, long sourceVersion) {
        return jdbcTemplate.query("""
                SELECT content FROM rag_docx_texts WHERE deliverable_id = ? AND source_version = ?
                """, (row, rowNumber) -> row.getString("content"), deliverableId, sourceVersion).stream().findFirst();
    }

    public void savePdfPages(long deliverableId, long sourceVersion, List<PageText> pages) {
        if (pages.isEmpty()) return;
        jdbcTemplate.batchUpdate("""
                INSERT INTO rag_pdf_pages (deliverable_id, source_version, page_number, content)
                VALUES (?, ?, ?, ?)
                """, pages.stream().map(page ->
                new Object[]{deliverableId, sourceVersion, page.number(), page.content()}).toList());
    }

    public Optional<PageText> findPdfPage(long deliverableId, long sourceVersion, Integer pageNumber) {
        return jdbcTemplate.query("""
                SELECT page_number, content
                FROM rag_pdf_pages
                WHERE deliverable_id = ? AND source_version = ?
                  AND page_number = COALESCE(?, page_number)
                ORDER BY page_number LIMIT 1
                """, (row, rowNumber) -> new PageText(row.getInt("page_number"), row.getString("content")),
                deliverableId, sourceVersion, pageNumber).stream().findFirst();
    }

    public void saveVersionChunks(
            long deliverableId, long sourceVersion, List<Chunk> chunks, List<float[]> embeddings,
            List<RagKeywordTokens> keywordTokens) {
        for (int chunkIndex = 0; chunkIndex < chunks.size(); chunkIndex++) {
            Chunk chunk = chunks.get(chunkIndex);
            jdbcTemplate.update(
                    """
                    INSERT INTO rag_chunks
                        (deliverable_id,source_version,ordinal,content,heading_path,start_line,end_line,page_number,embedding,
                         korean_body_tokens,korean_context_tokens,keyword_rule_version)
                    VALUES(?,?,?,?,?::jsonb,?,?,?,?::public.vector,
                           ARRAY(SELECT jsonb_array_elements_text(?::jsonb)),
                           ARRAY(SELECT jsonb_array_elements_text(?::jsonb)),?)
                    """,
                    deliverableId,
                    sourceVersion,
                    chunkIndex,
                    chunk.content(),
                    jsonMapper.writeValueAsString(chunk.headingPath()),
                    chunk.startLine(),
                    chunk.endLine(),
                    chunk.pageNumber(),
                    new PGvector(embeddings.get(chunkIndex)).toString(),
                    jsonMapper.writeValueAsString(keywordTokens.get(chunkIndex).body()),
                    jsonMapper.writeValueAsString(keywordTokens.get(chunkIndex).context()),
                    RagKoreanKeywords.RULE_VERSION);
        }
    }

    public List<KeywordRebuildSource> findKeywordRebuildSources(int limit) {
        return jdbcTemplate.query("""
                SELECT c.id,c.deliverable_id,c.source_version,c.content,c.heading_path::text,d.title
                FROM rag_chunks c
                JOIN deliverables d ON d.id=c.deliverable_id AND d.version=c.source_version
                JOIN rag_document_indexes i ON i.deliverable_id=d.id
                    AND i.source_version=d.version AND i.status='READY'
                WHERE c.keyword_rule_version<? ORDER BY c.id LIMIT ?
                """, (row, rowNumber) -> new KeywordRebuildSource(
                        row.getLong("id"), row.getLong("deliverable_id"), row.getLong("source_version"),
                        row.getString("title"), row.getString("content"),
                        List.of(jsonMapper.readValue(row.getString("heading_path"), String[].class))),
                RagKoreanKeywords.RULE_VERSION, limit);
    }

    public int updateKeywordTokens(KeywordRebuildSource source, RagKeywordTokens tokens) {
        return jdbcTemplate.update("""
                UPDATE rag_chunks c SET
                    korean_body_tokens=ARRAY(SELECT jsonb_array_elements_text(?::jsonb)),
                    korean_context_tokens=ARRAY(SELECT jsonb_array_elements_text(?::jsonb)),
                    keyword_rule_version=?
                WHERE c.id=? AND c.deliverable_id=? AND c.source_version=? AND c.keyword_rule_version<?
                  AND EXISTS (SELECT 1 FROM deliverables d JOIN rag_document_indexes i
                              ON i.deliverable_id=d.id AND i.source_version=d.version AND i.status='READY'
                              WHERE d.id=c.deliverable_id AND d.version=c.source_version)
                """, jsonMapper.writeValueAsString(tokens.body()), jsonMapper.writeValueAsString(tokens.context()),
                RagKoreanKeywords.RULE_VERSION, source.chunkId(), source.deliverableId(), source.sourceVersion(),
                RagKoreanKeywords.RULE_VERSION);
    }

    public record KeywordRebuildSource(
            long chunkId, long deliverableId, long sourceVersion, String title,
            String content, List<String> headingPath) {}

    public long countReadyByTeamId(long teamId) {
        return jdbcTemplate.queryForObject(
                """
                SELECT count(*) FROM deliverables d
                JOIN rag_document_indexes i ON i.deliverable_id=d.id AND i.source_version=d.version
                WHERE d.team_id=? AND i.status='READY'
                """,
                Long.class,
                teamId);
    }

    public List<RagContentGroup> searchCurrentSources(
            long teamId, UUID userId, String question, float[] embedding) {
        long began = System.nanoTime();
        String queryVector = new PGvector(embedding).toString();
        String keywordPatterns = jsonMapper.writeValueAsString(RagKeywordQuery.patterns(question));
        String koreanTerms = jsonMapper.writeValueAsString(koreanKeywords.queryTerms(question));
        List<SourceMatch> matches =
                jdbcTemplate.query(
                        """
                        WITH search_input AS (
                            SELECT ?::public.vector AS embedding,?::jsonb AS keyword_patterns,
                                   ?::jsonb AS korean_terms,?::integer AS keyword_rule_version
                        ), eligible AS MATERIALIZED (
                            SELECT c.id AS chunk_id,d.id AS deliverable_id,d.version AS source_version,
                                   d.title,d.type,
                                   CASE WHEN d.type='TEXT' THEN 'TEXT'
                                        ELSE upper(regexp_replace(d.original_filename, '^.*[.]', '')) END AS source_format,
                                   c.content,c.heading_path::text AS heading_path,
                                   c.start_line,c.end_line,c.page_number,c.ordinal,
                                   c.korean_body_tokens || c.korean_context_tokens AS korean_tokens,
                                   c.keyword_rule_version,
                                   c.embedding OPERATOR(public.<=>) q.embedding AS distance
                            FROM rag_chunks c
                            JOIN deliverables d ON d.id=c.deliverable_id AND d.version=c.source_version
                            JOIN rag_document_indexes i ON i.deliverable_id=d.id
                                AND i.source_version=d.version AND i.status='READY'
                            CROSS JOIN search_input q
                            WHERE d.team_id=?
                              AND (EXISTS (SELECT 1 FROM team_memberships m
                                          WHERE m.team_id=d.team_id AND m.user_id=? AND m.status='APPROVED')
                                   OR EXISTS (SELECT 1 FROM teams t JOIN space_memberships m ON m.space_id=t.space_id
                                              WHERE t.id=d.team_id AND m.user_id=? AND m.role='MANAGER'))
                        ), source_matches AS MATERIALIZED (
                            SELECT e.*,matches.korean_term_count FROM eligible e
                            CROSS JOIN LATERAL (
                                SELECT count(*) AS korean_term_count
                                FROM jsonb_array_elements((SELECT korean_terms FROM search_input)) AS keyword(term)
                                WHERE e.keyword_rule_version=(SELECT keyword_rule_version FROM search_input)
                                  AND ((keyword.term->>'text')=ANY(e.korean_tokens)
                                       OR (jsonb_array_length(keyword.term->'components')>0
                                           AND e.korean_tokens @> ARRAY(SELECT jsonb_array_elements_text(
                                               keyword.term->'components'))))
                            ) matches
                        ), body_groups AS (
                            SELECT e.content COLLATE "C" AS content,min(e.distance) AS distance,
                                   min(e.deliverable_id) AS first_deliverable_id,
                                   min(e.chunk_id) AS first_chunk_id,count(*) AS source_count,
                                   max(e.korean_term_count) AS korean_term_count
                            FROM source_matches e
                            GROUP BY e.content COLLATE "C"
                        ), vector_candidates AS (
                            SELECT content,row_number() OVER (
                                ORDER BY distance,first_deliverable_id,first_chunk_id) AS search_rank
                            FROM body_groups WHERE distance<?
                            ORDER BY distance,first_deliverable_id,first_chunk_id LIMIT ?
                        ), group_matches AS (
                            SELECT g.*,matches.term_count+g.korean_term_count AS term_count FROM body_groups g
                            CROSS JOIN LATERAL (
                                SELECT count(*) AS term_count
                                FROM jsonb_array_elements_text(
                                    (SELECT keyword_patterns FROM search_input)) AS keyword(pattern)
                                WHERE g.content ~* keyword.pattern
                            ) matches
                        ), keyword_candidates AS (
                            SELECT content,row_number() OVER (
                                ORDER BY term_count DESC,distance,first_deliverable_id,first_chunk_id) AS search_rank
                            FROM group_matches WHERE term_count>0
                            ORDER BY term_count DESC,distance,first_deliverable_id,first_chunk_id LIMIT ?
                        ), combined_candidates AS (
                            SELECT DISTINCT ON (content) content,search_rank AS best_rank,route
                            FROM (SELECT content,search_rank,0 AS route FROM keyword_candidates
                                  UNION ALL
                                  SELECT content,search_rank,1 AS route FROM vector_candidates) candidates
                            ORDER BY content,search_rank,route
                        ), selected_groups AS (
                            SELECT g.*,row_number() OVER (
                                ORDER BY c.best_rank,c.route,g.first_deliverable_id,g.first_chunk_id) AS group_rank
                            FROM body_groups g JOIN combined_candidates c ON c.content=g.content
                        ), document_locations AS (
                            SELECT e.*,g.group_rank,g.source_count,
                                   row_number() OVER (
                                PARTITION BY e.content COLLATE "C",e.deliverable_id
                                ORDER BY e.korean_term_count DESC,e.distance,e.ordinal) AS document_location_rank
                            FROM source_matches e JOIN selected_groups g ON e.content COLLATE "C"=g.content
                        ), source_locations AS (
                            SELECT e.*,row_number() OVER (
                                PARTITION BY e.content COLLATE "C"
                                ORDER BY e.document_location_rank,e.korean_term_count DESC,
                                         e.distance,e.deliverable_id,e.ordinal) AS source_rank
                            FROM document_locations e
                        )
                        SELECT * FROM source_locations WHERE source_rank<=?
                        ORDER BY group_rank,source_rank
                        """,
                        (row, rowNumber) ->
                                new SourceMatch(
                                        new RagSource(
                                                row.getLong("deliverable_id"),
                                                row.getLong("source_version"),
                                                row.getString("title"),
                                                DeliverableType.valueOf(row.getString("type")),
                                                row.getString("source_format"),
                                                row.getString("content"),
                                                List.of(
                                                        jsonMapper.readValue(
                                                                row.getString("heading_path"),
                                                                String[].class)),
                                                row.getInt("start_line"),
                                                row.getInt("end_line"),
                                                row.getObject("page_number", Integer.class)),
                                        row.getLong("source_count")),
                        queryVector,
                        keywordPatterns,
                        koreanTerms,
                        RagKoreanKeywords.RULE_VERSION,
                        teamId,
                        userId,
                        userId,
                        MAX_COSINE_DISTANCE,
                        MAX_SEARCH_CANDIDATES,
                        MAX_SEARCH_CANDIDATES,
                        MAX_GROUP_SOURCES);
        var sourcesByContent = new LinkedHashMap<String, List<RagSource>>();
        var countsByContent = new LinkedHashMap<String, Long>();
        for (SourceMatch match : matches) {
            sourcesByContent
                    .computeIfAbsent(match.source().content(), content -> new ArrayList<>())
                    .add(match.source());
            countsByContent.putIfAbsent(match.source().content(), match.sourceCount());
        }
        log.info("RAG search candidateGroups={} elapsedMs={}", sourcesByContent.size(),
                (System.nanoTime() - began) / 1_000_000);
        return sourcesByContent.entrySet().stream()
                .map(
                        entry ->
                                new RagContentGroup(
                                        entry.getKey(),
                                        entry.getValue(),
                                        countsByContent.get(entry.getKey())))
                .toList();
    }

    private record SourceMatch(
            RagSource source, long sourceCount) {}

    public RagIndexStatusResponse summarizeIndexStatus(
            long teamId, boolean enabled, int page, int size) {
        String countsQuery =
                """
                SELECT %s AS index_status,count(*) AS document_count
                %s
                GROUP BY index_status
                """
                        .formatted(CURRENT_INDEX_STATUS, TEAM_DELIVERABLES_JOIN);
        List<StatusCount> counts =
                jdbcTemplate.query(
                        countsQuery,
                        (row, rowNumber) ->
                                new StatusCount(
                                        Status.valueOf(row.getString("index_status")),
                                        row.getLong("document_count")),
                        teamId);
        long readyCount = count(counts, Status.READY);
        long preparingCount = count(counts, Status.PREPARING);
        long failedCount = count(counts, Status.FAILED);
        long unsupportedCount = count(counts, Status.UNSUPPORTED);
        String itemsQuery =
                """
                SELECT d.id AS deliverable_id,d.version AS source_version,d.title,
                       %s AS index_status,
                       CASE WHEN i.source_version=d.version AND i.status='FAILED'
                            THEN i.failure_code ELSE NULL END AS failure_code
                %s
                ORDER BY d.id DESC LIMIT ? OFFSET ?
                """
                        .formatted(CURRENT_INDEX_STATUS, TEAM_DELIVERABLES_JOIN);
        List<Item> items =
                jdbcTemplate.query(
                        itemsQuery,
                        (row, rowNumber) ->
                                new Item(
                                        row.getLong("deliverable_id"),
                                        row.getLong("source_version"),
                                        row.getString("title"),
                                        Status.valueOf(row.getString("index_status")),
                                        row.getString("failure_code") == null
                                                ? null
                                                : FailureCode.valueOf(
                                                        row.getString("failure_code"))),
                        teamId,
                        size,
                        (long) page * size);
        return new RagIndexStatusResponse(
                teamId,
                enabled,
                readyCount,
                preparingCount,
                failedCount,
                unsupportedCount,
                page,
                size,
                readyCount + preparingCount + failedCount + unsupportedCount,
                items);
    }

    private long count(List<StatusCount> counts, Status status) {
        return counts.stream()
                .filter(count -> count.status() == status)
                .mapToLong(StatusCount::count)
                .sum();
    }

    private record StatusCount(Status status, long count) {}
}
