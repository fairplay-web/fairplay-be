package com.fairplay.rag.service;

import static com.fairplay.rag.entity.RagDocumentIndex.EXECUTION_TIMEOUT;

import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.service.RagDocumentReader.DocumentFailure;
import com.fairplay.rag.service.RagIndexService.Execution;
import com.fairplay.rag.service.RagTextSplitter.Chunk;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Component
@RequiredArgsConstructor
public class RagIndexProcessor {
    private static final int MAX_BATCH_CHUNKS = 16;
    private static final int MAX_BATCH_BYTES = 32 * 1024;
    private final RagIndexService ragIndexService;
    private final RagDocumentReader ragDocumentReader;
    private final RagKeywordIndexService ragKeywordIndexService;
    private final OpenAiRagClient openAiRagClient;
    private final Clock clock;

    public void indexCurrentVersion(Execution execution) {
        RagIndexCancellation.checkInterrupted();
        var document = ragDocumentReader.read(execution.source());
        List<Chunk> chunks = document.chunks();
        var embeddings = new ArrayList<float[]>();
        int nextChunkIndex = 0;
        while (nextChunkIndex < chunks.size()) {
            RagIndexCancellation.checkInterrupted();
            if (!ragIndexService.isCurrentExecution(execution)) return;
            long remainingMillis =
                    Duration.between(
                                    LocalDateTime.now(clock),
                                    execution.startedAt().plus(EXECUTION_TIMEOUT))
                            .toMillis();
            if (remainingMillis <= 0) {
                throw new DocumentFailure(FailureCode.INDEX_TIMEOUT);
            }
            List<String> batch =
                    nextEmbeddingBatch(execution.source().getTitle(), chunks, nextChunkIndex);
            Duration timeout =
                    Duration.ofMillis(
                            Math.min(
                                    OpenAiRagClient.EMBEDDING_TIMEOUT.toMillis(), remainingMillis));
            embeddings.addAll(openAiRagClient.embed(batch, timeout));
            nextChunkIndex += batch.size();
        }
        var keywordTokens = ragKeywordIndexService.prepare(execution.source().getTitle(), chunks);
        RagIndexCancellation.checkInterrupted();
        ragIndexService.publishCurrentVersion(execution, document, embeddings, keywordTokens);
    }

    private List<String> nextEmbeddingBatch(String title, List<Chunk> chunks, int startIndex) {
        var batch = new ArrayList<String>();
        int batchBytes = 0;
        for (int chunkIndex = startIndex;
                chunkIndex < chunks.size() && batch.size() < MAX_BATCH_CHUNKS;
                chunkIndex++) {
            String text = RagEmbeddingText.format(title, chunks.get(chunkIndex));
            int chunkBytes = text.getBytes(StandardCharsets.UTF_8).length;
            if (batchBytes + chunkBytes > MAX_BATCH_BYTES) break;
            batch.add(text);
            batchBytes += chunkBytes;
        }
        return List.copyOf(batch);
    }
}
