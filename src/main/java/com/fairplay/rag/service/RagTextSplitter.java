package com.fairplay.rag.service;

import com.fairplay.rag.entity.RagDocumentIndex.FailureCode;
import com.fairplay.rag.service.RagDocumentReader.DocumentFailure;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class RagTextSplitter {
    static final int MAX_DOCUMENT_CHUNKS = 200;
    private static final int MAX_CHUNK_CHARACTERS = 700;
    private static final int MAX_OVERLAP_CHARACTERS = 100;
    private static final Pattern ATX_HEADING =
            Pattern.compile("^ {0,3}(#{1,6})\\s+(.+?)(?:\\s+#+)?\\s*$");
    private static final Pattern SETEXT_UNDERLINE = Pattern.compile(" {0,3}(=+|-+)\\s*");
    private static final Pattern CODE_FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$");

    public List<Chunk> splitMarkdown(String text) {
        return split(text, true, Map.of());
    }

    public List<Chunk> splitPlainText(String text) {
        return split(text, false, Map.of());
    }

    List<Chunk> splitDocumentText(String text, Map<Integer, Heading> documentHeadings) {
        return split(text, false, documentHeadings);
    }

    private List<Chunk> split(String text, boolean recognizeMarkdownStructure,
                              Map<Integer, Heading> documentHeadings) {
        String[] lines = text.split("\n", -1);
        var accumulator = new ChunkAccumulator(text, lines);
        String activeFence = null;
        int blockStart = -1;
        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            RagIndexCancellation.checkInterrupted();
            String line = lines[lineIndex];
            Heading heading = recognizeMarkdownStructure && activeFence == null
                    ? parseHeading(lines, lineIndex) : documentHeadings.get(lineIndex);
            if (heading != null) {
                accumulator.appendBlock(blockStart, lineIndex - 1, false);
                blockStart = -1;
                accumulator.startHeading(heading, lineIndex);
                lineIndex += heading.lineCount() - 1;
                continue;
            }
            Matcher fenceLine = CODE_FENCE.matcher(line);
            if (recognizeMarkdownStructure && fenceLine.matches()) {
                String nextFence = updateCodeFence(activeFence, fenceLine);
                if (activeFence == null) {
                    accumulator.appendBlock(blockStart, lineIndex - 1, false);
                    blockStart = lineIndex;
                } else if (nextFence == null) {
                    accumulator.appendBlock(blockStart, lineIndex, false);
                    blockStart = -1;
                }
                activeFence = nextFence;
                continue;
            }
            if (line.isBlank() && activeFence == null) {
                accumulator.appendBlock(blockStart, lineIndex - 1, false);
                blockStart = -1;
            } else if (blockStart == -1) {
                blockStart = lineIndex;
            }
        }
        accumulator.appendBlock(blockStart, lines.length - 1, false);
        accumulator.flush();
        return List.copyOf(accumulator.chunks);
    }

    private Heading parseHeading(String[] lines, int lineIndex) {
        String line = lines[lineIndex];
        Matcher atxHeading = ATX_HEADING.matcher(line);
        if (atxHeading.matches())
            return new Heading(atxHeading.group(1).length(), atxHeading.group(2), 1);
        if (!line.isBlank()
                && !line.startsWith("    ")
                && lineIndex + 1 < lines.length
                && SETEXT_UNDERLINE.matcher(lines[lineIndex + 1]).matches()) {
            int level = lines[lineIndex + 1].strip().startsWith("=") ? 1 : 2;
            return new Heading(level, line.strip(), 2);
        }
        return null;
    }

    private static String updateCodeFence(String activeFence, Matcher fenceLine) {
        String marker = fenceLine.group(1);
        if (activeFence == null) return marker;
        boolean closesFence =
                activeFence.charAt(0) == marker.charAt(0)
                        && marker.length() >= activeFence.length()
                        && fenceLine.group(2).isBlank();
        return closesFence ? null : activeFence;
    }

    record Heading(int level, String title, int lineCount) {}

    private static class ChunkAccumulator {
        private final String text;
        private final String[] lines;
        private final int[] lineOffsets;
        private final boolean[] structuralLines;
        private final boolean[] sentenceStarts;
        private final List<Chunk> chunks = new ArrayList<>();
        private final List<String> headingPath = new ArrayList<>();
        private List<String> chunkHeadingPath = List.of();
        private int startOffset = -1;
        private int endOffset;
        private boolean hasBody;

        private ChunkAccumulator(String text, String[] lines) {
            this.text = text;
            this.lines = lines;
            lineOffsets = new int[lines.length];
            for (int index = 1; index < lines.length; index++)
                lineOffsets[index] = lineOffsets[index - 1] + lines[index - 1].length() + 1;
            structuralLines = new boolean[lines.length];
            String activeFence = null;
            for (int index = 0; index < lines.length; index++) {
                RagIndexCancellation.checkInterrupted();
                String line = lines[index];
                var fence = CODE_FENCE.matcher(line);
                structuralLines[index] = activeFence != null || fence.matches()
                        || line.contains("|") || line.startsWith("    ");
                if (fence.matches()) activeFence = updateCodeFence(activeFence, fence);
            }
            sentenceStarts = new boolean[text.length() + 1];
            var sentences = BreakIterator.getSentenceInstance(Locale.KOREAN);
            sentences.setText(text);
            for (int boundary = sentences.first(); boundary != BreakIterator.DONE;
                    boundary = sentences.next()) {
                RagIndexCancellation.checkInterrupted();
                int next = boundary;
                while (next < text.length() && Character.isWhitespace(text.charAt(next))) next++;
                sentenceStarts[next] = true;
            }
        }

        private void startHeading(Heading heading, int lineIndex) {
            // 상위 절의 도입부는 첫 하위 절에 연결하고, 본문이 있는 형제 절은 구분한다.
            if (hasBody && heading.level() <= headingPath.size()) flush();
            while (headingPath.size() >= heading.level()) headingPath.removeLast();
            while (headingPath.size() < heading.level() - 1) headingPath.add("");
            headingPath.add(heading.title());
            appendBlock(lineIndex, lineIndex + heading.lineCount() - 1, true);
        }

        private void appendBlock(int firstLine, int lastLine, boolean isHeading) {
            if (firstLine < 0 || firstLine > lastLine) return;
            while (firstLine <= lastLine && lines[firstLine].isBlank()) firstLine++;
            while (lastLine >= firstLine && lines[lastLine].isBlank()) lastLine--;
            if (firstLine > lastLine) return;
            int blockStart = lineOffsets[firstLine];
            int blockEnd = lineOffsets[lastLine] + lines[lastLine].length();
            appendRange(blockStart, blockEnd, isHeading);
        }

        private void appendRange(int rangeStart, int rangeEnd, boolean isHeading) {
            List<String> currentPath =
                    headingPath.stream().filter(title -> !title.isBlank()).toList();
            if (startOffset < 0) {
                startOffset = rangeStart;
                chunkHeadingPath = currentPath;
            } else if (!hasBody) {
                chunkHeadingPath = currentPath;
            } else {
                int common = 0;
                while (common < chunkHeadingPath.size()
                        && common < currentPath.size()
                        && chunkHeadingPath.get(common).equals(currentPath.get(common))) common++;
                chunkHeadingPath = List.copyOf(chunkHeadingPath.subList(0, common));
            }
            endOffset = rangeEnd;
            if (!isHeading) hasBody = true;
        }

        private void flush() {
            if (startOffset < 0) return;
            // 같은 논리 절 안에서만 겹치며, 인용 위치는 원문의 연속 구간으로 유지한다.
            int rangeStart = startOffset;
            while (rangeStart < endOffset) {
                RagIndexCancellation.checkInterrupted();
                while (rangeStart < endOffset && text.charAt(rangeStart) == '\n') rangeStart++;
                if (rangeStart == endOffset) break;
                int hardEnd = Math.min(endOffset, rangeStart + MAX_CHUNK_CHARACTERS);
                int rangeEnd = chooseEnd(rangeStart, hardEnd,
                        isStructural(rangeStart) || isStructural(hardEnd - 1));
                boolean structural = isStructural(rangeStart) || isStructural(rangeEnd - 1);
                if (chunks.size() >= MAX_DOCUMENT_CHUNKS)
                    throw new DocumentFailure(FailureCode.DOCUMENT_LIMIT_EXCEEDED);
                chunks.add(new Chunk(text.substring(rangeStart, rangeEnd), chunkHeadingPath,
                        lineAt(rangeStart), lineAt(rangeEnd - 1), null));
                if (rangeEnd == endOffset) break;
                int overlap = Math.min(MAX_OVERLAP_CHARACTERS, (rangeEnd - rangeStart) / 2);
                rangeStart = structural ? rangeEnd - overlap
                        : chooseOverlapStart(rangeStart, rangeEnd, overlap);
                if (Character.isLowSurrogate(text.charAt(rangeStart))) rangeStart++;

            }
            startOffset = -1;
            hasBody = false;
        }

        private int chooseEnd(int start, int hardEnd, boolean structural) {
            if (hardEnd == endOffset) return hardEnd;
            if (Character.isHighSurrogate(text.charAt(hardEnd - 1))) hardEnd--;
            int minimum = start + MAX_CHUNK_CHARACTERS / 2;
            int paragraph = text.lastIndexOf("\n\n", hardEnd - 1);
            if (paragraph >= minimum) return paragraph;
            // Keep existing table/code splitting; prose boundaries do not parse these structures.
            if (structural) return hardEnd;
            for (int position = hardEnd; position >= minimum; position--)
                if (sentenceStarts[position] && !isStructural(position - 1)) return position;
            for (int position = hardEnd; position >= minimum; position--)
                if (isWordStart(position) && !isStructural(position)) return position;
            return hardEnd;
        }

        private int chooseOverlapStart(int previousStart, int end, int overlap) {
            int minimum = Math.max(previousStart + 1, end - overlap);
            for (int position = minimum; position < end; position++)
                if (sentenceStarts[position] && !isStructural(position)) return position;
            for (int position = minimum; position < end; position++)
                if (isWordStart(position) && !isStructural(position)) return position;
            return end;
        }

        private boolean isWordStart(int position) {
            return position > 0 && position < text.length()
                    && Character.isWhitespace(text.charAt(position - 1))
                    && !Character.isWhitespace(text.charAt(position));
        }

        private boolean isStructural(int offset) {
            return structuralLines[lineAt(offset) - 1];
        }

        private int lineAt(int offset) {
            int position = Arrays.binarySearch(lineOffsets, offset);
            return position >= 0 ? position + 1 : -position - 1;
        }
    }

    public record Chunk(String content, List<String> headingPath, int startLine, int endLine, Integer pageNumber) {}

}
