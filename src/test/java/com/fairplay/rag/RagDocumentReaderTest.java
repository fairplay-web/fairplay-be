package com.fairplay.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.deliverable.storage.PreparedFile;
import com.fairplay.rag.service.RagDocumentReader;
import com.fairplay.rag.service.RagDocxReader;
import com.fairplay.rag.service.RagPdfReader;
import com.fairplay.rag.service.RagTextSplitter;
import com.fairplay.rag.service.RagTextSplitter.Chunk;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CancellationException;

class RagDocumentReaderTest {
    @TempDir Path storageRoot;

    @ParameterizedTest
    @ValueSource(strings = {"notes.txt", "notes.md", "notes.pdf", "notes.docx"})
    @DisplayName("파일을 읽는 중 중단된 문서 준비는 청크를 반환하지 않는다")
    void interruptedDocumentReadStops(String filename) {
        // given
        var localFileStore = new LocalFileStore(storageRoot.toString()) {
            @Override
            public InputStream open(String fileKey) {
                Thread.currentThread().interrupt();
                return new ByteArrayInputStream(new byte[0]);
            }
        };
        var preparedFile = new PreparedFile("originals/unused", filename, "application/octet-stream", 0L);
        var source = new Deliverable(1L, null, UUID.randomUUID(), "자료", null,
                DeliverableType.FILE, null, preparedFile, LocalDateTime.now());
        var ragDocumentReader = new RagDocumentReader(localFileStore, new RagPdfReader(localFileStore),
                new RagDocxReader(localFileStore), new RagTextSplitter());

        // when
        try {
            // then
            assertThatThrownBy(() -> ragDocumentReader.read(source)).isInstanceOf(CancellationException.class);
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @CsvSource({"notes.md, true", "notes.txt, false"})
    @DisplayName("MD는 제목을 인식하고 TXT는 같은 제목 표기를 일반 본문으로 유지한다")
    void preservesFormatSpecificHeadingRecognition(String filename, boolean recognizesHeadings) {
        // given
        var localFileStore = new LocalFileStore(storageRoot.toString());
        String fileKey = "originals/" + UUID.randomUUID();
        byte[] fileBytes = "# 정책\r\n\r\n확정된 본문입니다.".getBytes(StandardCharsets.UTF_8);
        localFileStore.write(fileKey, fileBytes);
        var preparedFile = new PreparedFile(fileKey, filename, "text/plain", (long) fileBytes.length);
        var source = new Deliverable(1L, null, UUID.randomUUID(), "자료", null,
                DeliverableType.FILE, null, preparedFile, LocalDateTime.now());
        var ragDocumentReader = new RagDocumentReader(localFileStore, new RagPdfReader(localFileStore),
                new RagDocxReader(localFileStore), new RagTextSplitter());

        // when
        var document = ragDocumentReader.read(source);

        // then
        assertThat(document.chunks()).singleElement().satisfies(chunk -> {
            assertThat(chunk.content()).isEqualTo("# 정책\n\n확정된 본문입니다.");
            assertThat(chunk.startLine()).isEqualTo(1);
            assertThat(chunk.endLine()).isEqualTo(3);
            assertThat(chunk.pageNumber()).isNull();
            if (recognizesHeadings) {
                assertThat(chunk.headingPath()).containsExactly("정책");
            } else {
                assertThat(chunk.headingPath()).isEmpty();
            }
        });
    }

    @Test
    @DisplayName("긴 절은 최대700자와 최대100자 중첩을 지키며 원문·줄·문자 경계를 보존한다")
    void preservesContiguousOriginalRangesAndBoundedOverlap() {
        // given
        String firstSection = "# 관찰 기록\n\n" + "관찰값🌱".repeat(160) + "\n\n"
                + "확인값🔎".repeat(140);
        String text = firstSection + "\n\n# 별개 정책\n\n다른 절은 겹치지 않습니다.";
        var files = new LocalFileStore(storageRoot.toString());
        var reader = new RagDocumentReader(files, new RagPdfReader(files), new RagDocxReader(files), new RagTextSplitter());
        var source = new Deliverable(1L, null, UUID.randomUUID(), "관찰", null, DeliverableType.TEXT, text, null, LocalDateTime.now());

        // when
        var chunks = reader.read(source).chunks();

        // then
        int previousEnd = 0;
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
                assertThat(previousEnd - start).isBetween(1, 100);
            }
            previousEnd = end;
        }
        assertThat(chunks.getLast().content()).isEqualTo("# 별개 정책\n\n다른 절은 겹치지 않습니다.");
        assertThat(chunks.getLast().headingPath()).containsExactly("별개 정책");
        assertThat(chunks.subList(0, chunks.size() - 1))
                .allSatisfy(chunk -> assertThat(chunk.headingPath()).containsExactly("관찰 기록"));
    }
    @Test
    @DisplayName("일반 글은 문장 끝에서 나누고 중첩도 완전한 문장부터 시작하며 소수점과 URL을 보존한다")
    void proseUsesSentenceBoundaries() {
        var sentences = new java.util.ArrayList<String>();
        for (int index = 0; index < 60; index++)
            sentences.add("기록 " + index + "번의 환불 금액은 3.5원이며 안내 주소는 https://example.com/policy 입니다. ");
        String text = String.join("", sentences);
        var chunks = readText(text);
        assertThat(chunks.size()).isGreaterThan(1);
        for (int index = 0; index < chunks.size(); index++) {
            var chunk = chunks.get(index);
            assertThat(chunk.content()).startsWith("기록 ");
            assertThat(chunk.content().stripTrailing()).endsWith("입니다.");
            assertThat(chunk.content()).contains("3.5원", "https://example.com/policy");
        }
        assertOriginalCoverage(text, chunks);
    }

    @Test
    @DisplayName("700자보다 긴 문장은 단어 경계로 나누고 중첩도 단어 시작을 유지한다")
    void longSentenceUsesWordBoundaries() {
        var words = new java.util.ArrayList<String>();
        for (int index = 0; index < 250; index++) words.add("검토항목" + index);
        String text = String.join(" ", words) + ".";
        var chunks = readText(text);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.content()).startsWith("검토항목");
            assertThat(chunk.content().stripTrailing()).matches(".*(?:[0-9]|\\.)$");
        });
        assertOriginalCoverage(text, chunks);
    }

    @Test
    @DisplayName("공백이나 문장 경계가 없는 긴 글도 누락 없이 종료하며 중첩을 강제하지 않는다")
    void unbrokenTextPreservesAllCharacters() {
        String text = java.util.stream.IntStream.range(0, 1800)
                .collect(StringBuilder::new, (builder, index) -> builder.append((char) (0xAC00 + index)),
                        StringBuilder::append).toString();
        var chunks = readText(text);
        assertThat(chunks).extracting(chunk -> chunk.content().length()).containsExactly(700, 700, 400);
        assertOriginalCoverage(text, chunks);
    }

    @Test
    @DisplayName("긴 표와 코드에는 일반 글의 문장 및 단어 경계 규칙을 적용하지 않는다")
    void tablesAndCodeKeepCharacterSplitting() {
        String table = "| 항목 | 조건 |\n| --- | --- |\n" + "| 승인 | 신청 후 처리합니다. |\n".repeat(70);
        String code = "```java\n" + "String option = \"설정 값\";\n".repeat(70) + "```";
        for (String text : java.util.List.of(table, code)) {
            var chunks = readText(text);
            assertThat(chunks.getFirst().content()).isEqualTo(text.substring(0, 700));
            assertThat(chunks.get(1).content()).isEqualTo(text.substring(600, 1300));
            assertOriginalCoverage(text, chunks);
        }
    }

    private java.util.List<Chunk> readText(String text) {
        var files = new LocalFileStore(storageRoot.toString());
        var reader = new RagDocumentReader(files, new RagPdfReader(files), new RagDocxReader(files), new RagTextSplitter());
        return reader.read(new Deliverable(1L, null, UUID.randomUUID(), "자료", null,
                DeliverableType.TEXT, text, null, LocalDateTime.now())).chunks();
    }

    private void assertOriginalCoverage(String text, java.util.List<Chunk> chunks) {
        int previousEnd = 0;
        for (var chunk : chunks) {
            assertThat(chunk.content()).hasSizeBetween(1, 700);
            int start = text.indexOf(chunk.content(), Math.max(0, previousEnd - 100));
            assertThat(start).isGreaterThanOrEqualTo(0);
            assertThat(start).isLessThanOrEqualTo(previousEnd);
            int end = start + chunk.content().length();
            assertThat(end).isGreaterThan(previousEnd);
            assertThat(previousEnd - start).isBetween(0, 100);
            assertThat(chunk.startLine()).isEqualTo(1 + (int) text.substring(0, start).chars().filter(c -> c == '\n').count());
            assertThat(chunk.endLine()).isEqualTo(1 + (int) text.substring(0, end - 1).chars().filter(c -> c == '\n').count());
            previousEnd = end;
        }
        assertThat(text.substring(previousEnd)).isBlank();
    }

}
