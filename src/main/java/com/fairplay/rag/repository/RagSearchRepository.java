package com.fairplay.rag.repository;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.rag.dto.RagContentGroup;
import com.fairplay.rag.dto.RagSource;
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
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class RagSearchRepository {
    private static final int MAX_SEARCH_CANDIDATES = 20;
    private static final int MAX_GROUP_SOURCES = 5;
    private static final Logger log = LoggerFactory.getLogger(RagSearchRepository.class);
    private static final double MAX_COSINE_DISTANCE = 0.7;
    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;
    private final RagKoreanKeywords ragKoreanKeywords;

    public List<RagContentGroup> searchCurrentSources(
            long teamId, UUID userId, String question, float[] embedding) {
        long began = System.nanoTime();
        String queryVector = new PGvector(embedding).toString();
        String keywordPatterns = jsonMapper.writeValueAsString(RagKeywordQuery.patterns(question));
        String koreanTerms = jsonMapper.writeValueAsString(ragKoreanKeywords.queryTerms(question));
        List<SourceMatch> matches =
                jdbcTemplate.query(
                        """
                        WITH search_input AS (
                            SELECT ?::public.vector AS embedding,?::jsonb AS keyword_patterns,
                                   ?::jsonb AS korean_terms,?::integer AS keyword_rule_version
                        ), eligible AS MATERIALIZED (
                            SELECT c.id AS chunk_id,d.id AS deliverable_id,d.version AS source_version,
                                   d.title,d.type,c.content,c.heading_path::text AS heading_path,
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
}
