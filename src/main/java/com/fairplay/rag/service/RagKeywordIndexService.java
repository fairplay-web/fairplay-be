package com.fairplay.rag.service;

import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.dto.RagKeywordTokens;
import com.fairplay.rag.repository.RagChunkRepository;
import com.fairplay.rag.service.RagDocumentReader.Chunk;

import lombok.RequiredArgsConstructor;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class RagKeywordIndexService {
    private static final int REBUILD_BATCH_SIZE = 32;
    private final RagChunkRepository ragChunkRepository;
    private final RagKoreanKeywords ragKoreanKeywords;
    private final RagProperties ragProperties;

    public List<RagKeywordTokens> prepare(String title, List<Chunk> documentChunks) {
        return documentChunks.stream()
                .map(chunk -> prepare(title, chunk.content(), chunk.headingPath())).toList();
    }

    @Scheduled(scheduler = "ragScheduler",
            initialDelayString = "${app.rag.keyword-poll-delay:1000}",
            fixedDelayString = "${app.rag.keyword-poll-delay:1000}")
    public int rebuildBatch() {
        if (!ragProperties.isEnabled()) return 0;
        int updated = 0;
        for (var source : ragChunkRepository.findKeywordRebuildSources(REBUILD_BATCH_SIZE)) {
            // 형태소 분석 중 DB 잠금을 유지하지 않고 현재 원문·청크에만 결과를 반영한다.
            var tokens = prepare(source.title(), source.content(), source.headingPath());
            updated += ragChunkRepository.updateKeywordTokens(source, tokens);
        }
        return updated;
    }

    private RagKeywordTokens prepare(String title, String content, List<String> headingPath) {
        return new RagKeywordTokens(ragKoreanKeywords.documentTokens(content),
                ragKoreanKeywords.documentTokens(title + "\n" + String.join("\n", headingPath)));
    }
}
