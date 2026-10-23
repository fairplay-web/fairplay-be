package com.fairplay.rag.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
public class RagDocumentReader {
    private static final int MAX_DOCUMENT_BYTES = 1024 * 1024;
    private static final int MAX_DOCUMENT_CHARACTERS = 100_000;
    private static final int MAX_DOCUMENT_CHUNKS = 200;
    private static final int MAX_CHUNK_CHARACTERS = 1000;
    private static final Pattern ATX_HEADING =
            Pattern.compile("^ {0,3}(#{1,6})\\s+(.+?)(?:\\s+#+)?\\s*$");
    private static final Pattern SETEXT_UNDERLINE = Pattern.compile(" {0,3}(=+|-+)\\s*");
    private static final Pattern CODE_FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$");
    private final LocalFileStore files;

    public static boolean supports(Deliverable source) {
        if (source.getType() == DeliverableType.TEXT) return true;
        String filename = source.getOriginalFilename().toLowerCase(Locale.ROOT);
        return filename.endsWith(".txt") || filename.endsWith(".md");
    }

    public List<Chunk> read(Deliverable source) {
        String text = readNormalizedText(source);
        boolean markdown =
                source.getType() == DeliverableType.FILE
                        && source.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".md");
        return split(text, markdown);
    }

    public String readNormalizedText(Deliverable source) {
        String text =
                source.getType() == DeliverableType.FILE
                        ? readUtf8File(source.getFileKey())
                        : source.getText();
        text = normalizeText(text);
        validateText(text);
        return text;
    }

    private String readUtf8File(String fileKey) {
        try (var input = files.open(fileKey)) {
            byte[] bytes = input.readNBytes(MAX_DOCUMENT_BYTES + 1);
            if (bytes.length > MAX_DOCUMENT_BYTES)
                throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException failure) {
            throw new DocumentFailure(FailureCode.INVALID_TEXT, failure);
        } catch (IOException | ApiException failure) {
            throw new DocumentFailure(FailureCode.INVALID_TEXT, failure);
        }
    }

    private String normalizeText(String text) {
        if (text == null) throw new DocumentFailure(FailureCode.INVALID_TEXT);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private void validateText(String text) {
        if (text.length() > MAX_DOCUMENT_CHARACTERS
                || text.getBytes(StandardCharsets.UTF_8).length > MAX_DOCUMENT_BYTES)
            throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
        if (text.isBlank()) throw new DocumentFailure(FailureCode.EMPTY_TEXT);
        if (text.codePoints().anyMatch(RagDocumentReader::isInvalidControlCharacter))
            throw new DocumentFailure(FailureCode.INVALID_TEXT);
    }

    private static boolean isInvalidControlCharacter(int codePoint) {
        return codePoint == 127 || (codePoint < 32 && codePoint != '\n' && codePoint != '\t');
    }

    private List<Chunk> split(String text, boolean markdown) {
        String[] lines = text.split("\n", -1);
        var accumulator = new ChunkAccumulator();
        String activeFence = null;
        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            String line = lines[lineIndex];
            if (markdown && activeFence == null) {
                Heading heading = parseHeading(lines, lineIndex);
                if (heading != null) accumulator.startHeading(heading, lineIndex);
            }
            accumulator.appendLine(line, lineIndex + 1);
            Matcher fenceLine = CODE_FENCE.matcher(line);
            if (markdown && fenceLine.matches())
                activeFence = updateCodeFence(activeFence, fenceLine);
        }
        accumulator.flush(lines.length);
        if (accumulator.chunks.size() > MAX_DOCUMENT_CHUNKS)
            throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
        return List.copyOf(accumulator.chunks);
    }

    private Heading parseHeading(String[] lines, int lineIndex) {
        String line = lines[lineIndex];
        Matcher atxHeading = ATX_HEADING.matcher(line);
        if (atxHeading.matches())
            return new Heading(atxHeading.group(1).length(), atxHeading.group(2));
        if (!line.isBlank()
                && !line.startsWith("    ")
                && lineIndex + 1 < lines.length
                && SETEXT_UNDERLINE.matcher(lines[lineIndex + 1]).matches()) {
            int level = lines[lineIndex + 1].strip().startsWith("=") ? 1 : 2;
            return new Heading(level, line.strip());
        }
        return null;
    }

    private String updateCodeFence(String activeFence, Matcher fenceLine) {
        String marker = fenceLine.group(1);
        if (activeFence == null) return marker;
        boolean closesFence =
                activeFence.charAt(0) == marker.charAt(0)
                        && marker.length() >= activeFence.length()
                        && fenceLine.group(2).isBlank();
        return closesFence ? null : activeFence;
    }

    private record Heading(int level, String title) {}

    private static class ChunkAccumulator {
        private final List<Chunk> chunks = new ArrayList<>();
        private final List<String> headingPath = new ArrayList<>();
        private final StringBuilder content = new StringBuilder();
        private int startLine = 1;

        private void startHeading(Heading heading, int previousLineNumber) {
            flush(previousLineNumber);
            while (headingPath.size() >= heading.level()) headingPath.removeLast();
            // 생략된 제목 수준은 경로를 구성할 때만 유지하고 출처에서는 제외한다.
            while (headingPath.size() < heading.level() - 1) headingPath.add("");
            headingPath.add(heading.title());
        }

        private void appendLine(String line, int lineNumber) {
            if (line.isBlank()) {
                flush(lineNumber - 1);
                return;
            }
            int offset = 0;
            while (offset < line.length()) {
                if (!content.isEmpty()
                        && content.length() + 1 + line.length() - offset > MAX_CHUNK_CHARACTERS)
                    flush(lineNumber - 1);
                if (content.isEmpty()) startLine = lineNumber;
                else content.append('\n');
                int end = Math.min(line.length(), offset + MAX_CHUNK_CHARACTERS - content.length());
                if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) end--;
                content.append(line, offset, end);
                offset = end;
                if (offset < line.length()) flush(lineNumber);
            }
        }

        private void flush(int endLine) {
            if (content.isEmpty()) return;
            chunks.add(
                    new Chunk(
                            content.toString(),
                            headingPath.stream().filter(heading -> !heading.isBlank()).toList(),
                            startLine,
                            Math.max(startLine, endLine)));
            content.setLength(0);
        }
    }

    public record Chunk(String content, List<String> headingPath, int startLine, int endLine) {}

    public static class DocumentFailure extends RuntimeException {
        private final FailureCode code;

        public DocumentFailure(FailureCode code, Throwable cause) {
            super("RAG 문서 준비 실패", cause);
            this.code = code;
        }

        public DocumentFailure(FailureCode code) {
            this.code = code;
        }

        public FailureCode code() {
            return code;
        }
    }
}
