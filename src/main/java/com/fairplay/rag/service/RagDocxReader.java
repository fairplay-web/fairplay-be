package com.fairplay.rag.service;

import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.service.RagDocumentReader.DocumentFailure;
import com.fairplay.rag.service.RagTextSplitter.Heading;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ooxml.POIXMLException;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRelation;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipInputStream;

@Component
@RequiredArgsConstructor
public class RagDocxReader {
    private static final int MAX_FILE_BYTES = 10 * 1024 * 1024;
    private static final int MAX_EXPANDED_BYTES = 32 * 1024 * 1024;
    private static final int MAX_XML_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PACKAGE_ENTRIES = 256;
    private static final Pattern HEADING_STYLE = Pattern.compile("heading([1-9])", Pattern.CASE_INSENSITIVE);
    private final LocalFileStore localFileStore;

    ExtractedText read(String fileKey, int maxCharacters) {
        try (var input = RagIndexCancellation.interruptible(localFileStore.open(fileKey))) {
            byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
            if (bytes.length > MAX_FILE_BYTES) throw limitExceeded();
            validatePackageSize(bytes);
            try (var document = new XWPFDocument(RagIndexCancellation.interruptible(new ByteArrayInputStream(bytes)))) {
                if (!XWPFRelation.DOCUMENT.getContentType().equals(document.getPackagePart().getContentType()))
                    throw new DocumentFailure(FailureCode.INVALID_TEXT);
                var extracted = new DocumentText(maxCharacters);
                for (var element : document.getBodyElements()) {
                    RagIndexCancellation.checkInterrupted();
                    if (element instanceof XWPFParagraph paragraph) {
                        extracted.append(paragraphText(paragraph), headingLevel(document, paragraph));
                    } else if (element instanceof XWPFTable table) {
                        appendTable(table, extracted);
                    }
                }
                return new ExtractedText(extracted.content.toString(), Map.copyOf(extracted.headings));
            }
        } catch (IOException | ApiException | POIXMLException | IllegalArgumentException failure) {
            throw new DocumentFailure(FailureCode.INVALID_TEXT, failure);
        }
    }

    private void validatePackageSize(byte[] bytes) throws IOException {
        try (var archive = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            var buffer = new byte[8192];
            int entryCount = 0;
            int expandedBytes = 0;
            for (var entry = archive.getNextEntry(); entry != null; entry = archive.getNextEntry()) {
                RagIndexCancellation.checkInterrupted();
                if (++entryCount > MAX_PACKAGE_ENTRIES) throw limitExceeded();
                String name = entry.getName().toLowerCase(Locale.ROOT);
                boolean xml = name.endsWith(".xml") || name.endsWith(".rels");
                int entryBytes = 0;
                for (int count; (count = archive.read(buffer)) != -1;) {
                    RagIndexCancellation.checkInterrupted();
                    entryBytes += count;
                    expandedBytes += count;
                    if (expandedBytes > MAX_EXPANDED_BYTES || (xml && entryBytes > MAX_XML_BYTES))
                        throw limitExceeded();
                }
            }
        }
    }

    private void appendTable(XWPFTable table, DocumentText extracted) {
        for (var row : table.getRows()) {
            RagIndexCancellation.checkInterrupted();
            var cells = row.getTableCells().stream()
                    .map(cell -> cell.getParagraphs().stream().map(this::paragraphText)
                            .collect(Collectors.joining(" ")).replace('\n', ' ').strip())
                    .toList();
            if (cells.stream().anyMatch(cell -> !cell.isBlank())) {
                extracted.append(String.join(" | ", cells), 0);
            }
        }
    }

    private String paragraphText(XWPFParagraph paragraph) {
        RagIndexCancellation.checkInterrupted();
        return paragraph.getRuns().stream()
                .filter(run -> run.getCTR().sizeOfDelTextArray() == 0)
                .map(XWPFRun::text)
                .collect(Collectors.joining())
                .replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    private int headingLevel(XWPFDocument document, XWPFParagraph paragraph) {
        var properties = paragraph.getCTP().getPPr();
        if (properties != null && properties.getOutlineLvl() != null)
            return headingLevel(properties.getOutlineLvl().getVal());
        String styleId = paragraph.getStyleID();
        if (styleId == null) return 0;
        var style = document.getStyles() == null ? null : document.getStyles().getStyle(styleId);
        if (style != null) {
            var styleProperties = style.getCTStyle().getPPr();
            if (styleProperties != null && styleProperties.getOutlineLvl() != null)
                return headingLevel(styleProperties.getOutlineLvl().getVal());
        }
        var matcher = HEADING_STYLE.matcher(styleId);
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    private int headingLevel(BigInteger outlineLevel) {
        if (outlineLevel == null || outlineLevel.signum() < 0 || outlineLevel.bitLength() > 4) return 0;
        int level = outlineLevel.intValue();
        return level < 9 ? level + 1 : 0;
    }

    private static DocumentFailure limitExceeded() {
        return new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
    }

    record ExtractedText(String content, Map<Integer, Heading> headings) {}

    private static class DocumentText {
        private final int maxCharacters;
        private final StringBuilder content = new StringBuilder();
        private final Map<Integer, Heading> headings = new LinkedHashMap<>();
        private int nextLine;

        DocumentText(int maxCharacters) {
            this.maxCharacters = maxCharacters;
        }

        void append(String text, int headingLevel) {
            if (text.isBlank()) return;
            if (!content.isEmpty()) content.append("\n\n");
            if (content.length() + text.length() > maxCharacters) throw limitExceeded();
            int lineCount = 1 + (int) text.chars().filter(character -> character == '\n').count();
            if (headingLevel > 0) {
                String title = text.replace('\n', ' ').strip();
                headings.put(nextLine, new Heading(headingLevel, title, lineCount));
            }
            content.append(text);
            nextLine += lineCount + 1;
        }
    }
}
