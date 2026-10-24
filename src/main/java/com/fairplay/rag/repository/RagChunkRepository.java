package com.fairplay.rag.repository;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.rag.dto.RagIndexStatusResponse;
import com.fairplay.rag.dto.RagIndexStatusResponse.Item;
import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.entity.RagDocumentIndex.Status;
import com.fairplay.rag.service.RagDocumentReader.Chunk;
import com.pgvector.PGvector;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class RagChunkRepository {
    private static final int MAX_SEARCH_CANDIDATES = 20;
    private static final int MAX_SEARCH_RESULTS = 5;
    private static final int RRF_RANK_OFFSET = 60;
    private static final double MAX_COSINE_DISTANCE = 0.7;
    private static final String CURRENT_INDEX_STATUS =
            """
            CASE WHEN d.type<>'TEXT' AND lower(d.original_filename) !~ '[.](txt|md)$' THEN 'UNSUPPORTED'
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

    public void deleteByDeliverableId(long deliverableId) {
        jdbcTemplate.update("DELETE FROM rag_chunks WHERE deliverable_id=?", deliverableId);
    }

    public void saveVersionChunks(
            long deliverableId, long sourceVersion, List<Chunk> chunks, List<float[]> embeddings) {
        for (int chunkIndex = 0; chunkIndex < chunks.size(); chunkIndex++) {
            Chunk chunk = chunks.get(chunkIndex);
            jdbcTemplate.update(
                    """
                    INSERT INTO rag_chunks
                        (deliverable_id,source_version,ordinal,content,heading_path,start_line,end_line,embedding)
                    VALUES(?,?,?,?,?::jsonb,?,?,?::public.vector)
                    """,
                    deliverableId,
                    sourceVersion,
                    chunkIndex,
                    chunk.content(),
                    jsonMapper.writeValueAsString(chunk.headingPath()),
                    chunk.startLine(),
                    chunk.endLine(),
                    new PGvector(embeddings.get(chunkIndex)).toString());
        }
    }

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

    public List<RagSource> searchCurrentSources(
            long teamId, UUID userId, String question, float[] embedding) {
        String queryVector = new PGvector(embedding).toString();
        String keywordPatterns = jsonMapper.writeValueAsString(RagKeywordQuery.patterns(question));
        List<RagSource> candidates =
                jdbcTemplate.query(
                        """
                        WITH search_input AS (
                            SELECT ?::public.vector AS embedding,?::jsonb AS keyword_patterns
                        ), eligible AS MATERIALIZED (
                            SELECT c.id AS chunk_id,d.id AS deliverable_id,d.version AS source_version,
                                   d.title,d.type,c.content,c.heading_path::text AS heading_path,
                                   c.start_line,c.end_line,c.ordinal,
                                   c.embedding OPERATOR(public.<=>) q.embedding AS distance
                            FROM rag_chunks c
                            JOIN deliverables d ON d.id=c.deliverable_id AND d.version=c.source_version
                            JOIN rag_document_indexes i ON i.deliverable_id=d.id
                                AND i.source_version=d.version AND i.status='READY'
                            CROSS JOIN search_input q
                            WHERE d.team_id=?
                              AND EXISTS (SELECT 1 FROM team_memberships m
                                          WHERE m.team_id=d.team_id AND m.user_id=? AND m.status='APPROVED')
                        ), vector_candidates AS (
                            SELECT chunk_id,row_number() OVER (
                                ORDER BY distance,deliverable_id,ordinal) AS search_rank
                            FROM eligible WHERE distance<?
                            ORDER BY distance,deliverable_id,ordinal LIMIT ?
                        ), keyword_matches AS (
                            SELECT e.*,matches.term_count FROM eligible e
                            CROSS JOIN LATERAL (
                                SELECT count(*) AS term_count
                                FROM jsonb_array_elements_text(
                                    (SELECT keyword_patterns FROM search_input)) AS keyword(pattern)
                                WHERE e.content ~* keyword.pattern
                            ) matches
                            WHERE matches.term_count>0
                        ), keyword_candidates AS (
                            SELECT chunk_id,row_number() OVER (
                                ORDER BY term_count DESC,distance,deliverable_id,ordinal) AS search_rank
                            FROM keyword_matches
                            ORDER BY term_count DESC,distance,deliverable_id,ordinal LIMIT ?
                        ), ranked_candidates AS (
                            SELECT * FROM vector_candidates UNION ALL SELECT * FROM keyword_candidates
                        ), fused_scores AS (
                            SELECT chunk_id,sum(1.0/(?+search_rank)) AS score
                            FROM ranked_candidates GROUP BY chunk_id
                        )
                        SELECT e.* FROM eligible e JOIN fused_scores f ON f.chunk_id=e.chunk_id
                        ORDER BY f.score DESC,e.distance,e.deliverable_id,e.ordinal
                        LIMIT ?
                        """,
                        (row, rowNumber) ->
                                new RagSource(
                                        row.getLong("deliverable_id"),
                                        row.getLong("source_version"),
                                        row.getString("title"),
                                        DeliverableType.valueOf(row.getString("type")),
                                        row.getString("content"),
                                        List.of(
                                                jsonMapper.readValue(
                                                        row.getString("heading_path"),
                                                        String[].class)),
                                        row.getInt("start_line"),
                                        row.getInt("end_line")),
                        queryVector,
                        keywordPatterns,
                        teamId,
                        userId,
                        MAX_COSINE_DISTANCE,
                        MAX_SEARCH_CANDIDATES,
                        MAX_SEARCH_CANDIDATES,
                        RRF_RANK_OFFSET,
                        MAX_SEARCH_CANDIDATES * 2);
        var selectedSourcesByContent = new LinkedHashMap<String, RagSource>();
        for (RagSource candidate : candidates) {
            selectedSourcesByContent.putIfAbsent(candidate.content(), candidate);
            if (selectedSourcesByContent.size() == MAX_SEARCH_RESULTS) break;
        }
        return List.copyOf(selectedSourcesByContent.values());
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
