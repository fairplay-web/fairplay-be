package com.fairplay.rag.repository;

import com.fairplay.rag.dto.RagIndexStatusResponse;
import com.fairplay.rag.dto.RagIndexStatusResponse.Item;
import com.fairplay.rag.dto.RagKeywordTokens;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.entity.RagDocumentIndex.Status;
import com.fairplay.rag.service.RagTextSplitter.Chunk;
import com.fairplay.rag.service.RagDocumentReader.PageText;
import com.fairplay.rag.service.RagKoreanKeywords;
import com.pgvector.PGvector;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class RagChunkRepository {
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
