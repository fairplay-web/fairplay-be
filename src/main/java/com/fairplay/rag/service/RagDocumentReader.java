package com.fairplay.rag.service;

import static com.fairplay.rag.service.RagTextSplitter.MAX_DOCUMENT_CHUNKS;

import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.entity.Deliverable;
import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.service.RagTextSplitter.Chunk;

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

@Component
@RequiredArgsConstructor
public class RagDocumentReader {
    private static final int MAX_DOCUMENT_BYTES = 1024 * 1024;
    private static final int MAX_DOCUMENT_CHARACTERS = 100_000;
    private final LocalFileStore localFileStore;
    private final RagPdfReader ragPdfReader;
    private final RagDocxReader ragDocxReader;
    private final RagTextSplitter ragTextSplitter;

    public static boolean supports(Deliverable source) {
        if (source.getType() == DeliverableType.TEXT) return true;
        String filename = source.getOriginalFilename().toLowerCase(Locale.ROOT);
        return filename.endsWith(".txt") || filename.endsWith(".md") || filename.endsWith(".pdf")
                || filename.endsWith(".docx");
    }

    public Document read(Deliverable source) {
        RagIndexCancellation.checkInterrupted();
        if (isPdf(source)) return readPdf(source);
        if (isDocx(source)) return readDocx(source);
        String text = readNormalizedText(source);
        boolean markdown =
                source.getType() == DeliverableType.FILE
                        && source.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".md");
        List<Chunk> chunks = markdown || source.getType() == DeliverableType.TEXT
                ? ragTextSplitter.splitMarkdown(text) : ragTextSplitter.splitPlainText(text);
        return new Document(chunks, List.of(), null);
    }

    private Document readPdf(Deliverable source) {
        var pages = new ArrayList<PageText>();
        List<Chunk> chunks = new ArrayList<>();
        for (var page : ragPdfReader.readPages(source.getFileKey(), MAX_DOCUMENT_CHARACTERS)) {
            RagIndexCancellation.checkInterrupted();
            String content = normalizeText(page.content());
            validateText(content);
            pages.add(new PageText(page.number(), content));
            for (Chunk chunk : ragTextSplitter.splitPlainText(content)) {
                if (chunks.size() >= MAX_DOCUMENT_CHUNKS)
                    throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
                chunks.add(new Chunk(chunk.content(), List.of(), chunk.startLine(), chunk.endLine(), page.number()));
            }
        }
        return new Document(List.copyOf(chunks), List.copyOf(pages), null);
    }

    private Document readDocx(Deliverable source) {
        var document = ragDocxReader.read(source.getFileKey(), MAX_DOCUMENT_CHARACTERS);
        String content = normalizeText(document.content());
        validateText(content);
        List<Chunk> chunks = ragTextSplitter.splitDocumentText(content, document.headings());
        return new Document(chunks, List.of(), content);
    }

    public static boolean isPdf(Deliverable source) {
        return source.getType() == DeliverableType.FILE
                && source.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".pdf");
    }

    public static boolean isDocx(Deliverable source) {
        return source.getType() == DeliverableType.FILE
                && source.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".docx");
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
        try (var input = RagIndexCancellation.interruptible(localFileStore.open(fileKey))) {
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

    public record PageText(int number, String content) {}

    public record Document(List<Chunk> chunks, List<PageText> pages, String docxText) {}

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
