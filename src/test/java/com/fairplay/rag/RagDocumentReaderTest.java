package com.fairplay.rag;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.rag.service.RagDocumentReader;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.UUID;

class RagDocumentReaderTest {
    @TempDir Path storageRoot;

    @Test
    @DisplayName("긴 절은 최대700자와 최대100자 중첩을 지키며 원문·줄·문자 경계를 보존한다")
    void preservesContiguousOriginalRangesAndBoundedOverlap() {
        // given
        String firstSection = "# 관찰 기록\n\n" + "관찰값🌱".repeat(160) + "\n\n"
                + "확인값🔎".repeat(140);
        String text = firstSection + "\n\n# 별개 정책\n\n다른 절은 겹치지 않습니다.";
        var reader = new RagDocumentReader(new LocalFileStore(storageRoot.toString()));
        var source = new Deliverable(1L, null, UUID.randomUUID(), "관찰", null,
                DeliverableCategory.OTHER, DeliverableType.TEXT, text, null, LocalDateTime.now());

        // when
        var chunks = reader.read(source);

        // then
        int previousEnd = 0;
        int overlappingPairs = 0;
        for (var chunk : chunks) {
            assertThat(chunk.content()).hasSizeBetween(1, 700);
            int start = text.indexOf(chunk.content(), Math.max(0, previousEnd - 100));
            assertThat(start).isGreaterThanOrEqualTo(0);
            int end = start + chunk.content().length();
            assertThat(Character.isLowSurrogate(chunk.content().charAt(0))).isFalse();
            assertThat(Character.isHighSurrogate(chunk.content().charAt(chunk.content().length() - 1))).isFalse();
            assertThat(chunk.startLine()).isEqualTo(1 + (int) text.substring(0, start).chars().filter(c -> c == '\n').count());
            assertThat(chunk.endLine()).isEqualTo(1 + (int) text.substring(0, end - 1).chars().filter(c -> c == '\n').count());
            if (start < previousEnd) {
                overlappingPairs++;
                assertThat(previousEnd - start).isBetween(1, 100);
            }
            previousEnd = end;
        }
        assertThat(overlappingPairs).isPositive();
        assertThat(chunks.getLast().content()).isEqualTo("# 별개 정책\n\n다른 절은 겹치지 않습니다.");
        assertThat(chunks.getLast().headingPath()).containsExactly("별개 정책");
        assertThat(chunks.subList(0, chunks.size() - 1))
                .allSatisfy(chunk -> assertThat(chunk.headingPath()).containsExactly("관찰 기록"));
    }
}
