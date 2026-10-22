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

import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class RagChunkRepository {
    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;
    private static final String CURRENT_STATE =
            """
            CASE WHEN d.type<>'TEXT' AND lower(d.original_filename) !~ '[.](txt|md)$' THEN 'UNSUPPORTED'
                 WHEN i.source_version=d.version THEN i.status ELSE 'PREPARING' END
            """;

    public void deleteByDeliverableId(long deliverableId) {
        jdbcTemplate.update("DELETE FROM rag_chunks WHERE deliverable_id=?", deliverableId);
    }

    public void saveVersionChunks(
            long id, long version, List<Chunk> chunks, List<float[]> vectors) {
        for (int index = 0; index < chunks.size(); index++) {
            Chunk chunk = chunks.get(index);
            jdbcTemplate.update(
                    "INSERT INTO"
                        + " rag_chunks(deliverable_id,source_version,ordinal,content,heading_path,start_line,end_line,embedding)"
                        + " VALUES(?,?,?,?,?::jsonb,?,?,?::public.vector)",
                    id,
                    version,
                    index,
                    chunk.content(),
                    jsonMapper.writeValueAsString(chunk.headingPath()),
                    chunk.startLine(),
                    chunk.endLine(),
                    new PGvector(vectors.get(index)).toString());
        }
    }

    public long countReadyByTeamId(long teamId) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM deliverables d JOIN rag_document_indexes i ON"
                    + " i.deliverable_id=d.id AND i.source_version=d.version WHERE d.team_id=? AND"
                    + " i.status='READY'",
                Long.class,
                teamId);
    }

    public List<RagSource> searchCurrentSources(long teamId, UUID userId, float[] embedding) {
        String vector = new PGvector(embedding).toString();
        return jdbcTemplate.query(
                """
                SELECT d.id,d.version,d.title,d.type,c.content,c.heading_path::text,c.start_line,c.end_line
                FROM rag_chunks c JOIN deliverables d ON d.id=c.deliverable_id AND d.version=c.source_version
                JOIN rag_document_indexes i ON i.deliverable_id=d.id AND i.source_version=d.version AND i.status='READY'
                WHERE d.team_id=? AND EXISTS (SELECT 1 FROM team_memberships m WHERE m.team_id=d.team_id AND m.user_id=? AND m.status='APPROVED')
                  AND c.embedding OPERATOR(public.<=>) ?::public.vector < 0.7
                ORDER BY c.embedding OPERATOR(public.<=>) ?::public.vector,d.id,c.ordinal LIMIT 5
                """,
                (row, rowNumber) ->
                        new RagSource(
                                row.getLong(1),
                                row.getLong(2),
                                row.getString(3),
                                DeliverableType.valueOf(row.getString(4)),
                                row.getString(5),
                                List.of(jsonMapper.readValue(row.getString(6), String[].class)),
                                row.getInt(7),
                                row.getInt(8)),
                teamId,
                userId,
                vector,
                vector);
    }

    public RagIndexStatusResponse summarizeIndexStatus(
            long teamId, boolean enabled, int page, int size) {
        String from =
                " FROM deliverables d LEFT JOIN rag_document_indexes i ON i.deliverable_id=d.id"
                        + " WHERE d.team_id=?";
        var counts =
                jdbcTemplate.query(
                        "SELECT " + CURRENT_STATE + " AS state,count(*)" + from + " GROUP BY state",
                        (row, index) -> new Count(Status.valueOf(row.getString(1)), row.getLong(2)),
                        teamId);
        long ready = count(counts, Status.READY),
                preparing = count(counts, Status.PREPARING),
                failed = count(counts, Status.FAILED),
                unsupported = count(counts, Status.UNSUPPORTED);
        List<Item> items =
                jdbcTemplate.query(
                        "SELECT d.id,d.version,d.title,"
                                + CURRENT_STATE
                                + " AS state,CASE WHEN i.source_version=d.version AND"
                                + " i.status='FAILED' THEN i.failure_code ELSE NULL END"
                                + from
                                + " ORDER BY d.id DESC LIMIT ? OFFSET ?",
                        (row, index) ->
                                new Item(
                                        row.getLong(1),
                                        row.getLong(2),
                                        row.getString(3),
                                        Status.valueOf(row.getString(4)),
                                        row.getString(5) == null
                                                ? null
                                                : FailureCode.valueOf(row.getString(5))),
                        teamId,
                        size,
                        (long) page * size);
        return new RagIndexStatusResponse(
                teamId,
                enabled,
                ready,
                preparing,
                failed,
                unsupported,
                page,
                size,
                ready + preparing + failed + unsupported,
                items);
    }

    private long count(List<Count> counts, Status status) {
        return counts.stream()
                .filter(value -> value.status() == status)
                .mapToLong(Count::count)
                .sum();
    }

    private record Count(Status status, long count) {}
}
