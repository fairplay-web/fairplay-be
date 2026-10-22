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
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
public class RagDocumentReader {
    public static final int MAX_BYTES = 1048576;
    private static final Pattern HEADING =
            Pattern.compile("^ {0,3}(#{1,6})\\s+(.+?)(?:\\s+#+)?\\s*$");
    private final LocalFileStore files;

    public static boolean supports(Deliverable source) {
        if (source.getType() == DeliverableType.TEXT) return true;
        String name = source.getOriginalFilename().toLowerCase(Locale.ROOT);
        return name.endsWith(".txt") || name.endsWith(".md");
    }

    public List<Chunk> read(Deliverable source) {
        String text = source.getText();
        if (source.getType() == DeliverableType.FILE) {
            try (var input = files.open(source.getFileKey())) {
                byte[] bytes = input.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES)
                    throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
                text =
                        StandardCharsets.UTF_8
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
        if (text == null) throw new DocumentFailure(FailureCode.INVALID_TEXT);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        if (text.length() > 100000 || text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
        if (text.isBlank()) throw new DocumentFailure(FailureCode.EMPTY_TEXT);
        if (text.codePoints()
                .anyMatch(code -> code == 127 || (code < 32 && code != '\n' && code != '\t')))
            throw new DocumentFailure(FailureCode.INVALID_TEXT);
        boolean markdown =
                source.getType() == DeliverableType.FILE
                        && source.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".md");
        return split(text, markdown);
    }

    private List<Chunk> split(String text, boolean markdown) {
        var chunks = new ArrayList<Chunk>();
        var headings = new ArrayList<String>();
        String[] lines = text.split("\n", -1);
        StringBuilder content = new StringBuilder();
        int startLine = 1;
        String fence = null;
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            var fenceLine = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$").matcher(line);
            boolean isFence = markdown && fenceLine.matches();
            var heading = HEADING.matcher(line);
            boolean atx = markdown && fence == null && heading.matches();
            boolean setext =
                    markdown
                            && fence == null
                            && !line.isBlank()
                            && !line.startsWith("    ")
                            && index + 1 < lines.length
                            && lines[index + 1].matches(" {0,3}(=+|-+)\\s*");
            if (atx || setext) {
                flush(chunks, content, headings, startLine, index);
                int depth =
                        atx
                                ? heading.group(1).length()
                                : (lines[index + 1].strip().startsWith("=") ? 1 : 2);
                while (headings.size() >= depth) headings.removeLast();
                // 생략된 제목 수준은 빈 문자열 대신 실제 존재하는 경로만 제공한다.
                while (headings.size() < depth - 1) headings.add("");
                headings.add(atx ? heading.group(2) : line.strip());
            }
            if (line.isBlank()) {
                flush(chunks, content, headings, startLine, index);
                continue;
            }
            int offset = 0;
            while (offset < line.length()) {
                if (!content.isEmpty() && content.length() + 1 + line.length() - offset > 1000)
                    flush(chunks, content, headings, startLine, index);
                if (content.isEmpty()) startLine = index + 1;
                else content.append('\n');
                int end = Math.min(line.length(), offset + 1000 - content.length());
                if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) end--;
                content.append(line, offset, end);
                offset = end;
                if (offset < line.length()) flush(chunks, content, headings, startLine, index + 1);
            }
            if (isFence) {
                String marker = fenceLine.group(1);
                if (fence == null) fence = marker;
                else if (fence.charAt(0) == marker.charAt(0)
                        && marker.length() >= fence.length()
                        && fenceLine.group(2).isBlank()) fence = null;
            }
        }
        flush(chunks, content, headings, startLine, lines.length);
        if (chunks.size() > 200) throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
        return List.copyOf(chunks);
    }

    private void flush(
            List<Chunk> chunks, StringBuilder content, List<String> headings, int start, int end) {
        if (content.isEmpty()) return;
        chunks.add(
                new Chunk(
                        content.toString(),
                        headings.stream().filter(value -> !value.isBlank()).toList(),
                        start,
                        Math.max(start, end)));
        content.setLength(0);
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
