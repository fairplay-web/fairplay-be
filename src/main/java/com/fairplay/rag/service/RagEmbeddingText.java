package com.fairplay.rag.service;

import com.fairplay.rag.service.RagDocumentReader.Chunk;

final class RagEmbeddingText {
    private static final int MAX_HEADING_CHARACTERS = 200;

    private RagEmbeddingText() {}

    static String format(String title, Chunk chunk) {
        String heading = String.join(" / ", chunk.headingPath());
        if (heading.length() > MAX_HEADING_CHARACTERS) {
            int end = MAX_HEADING_CHARACTERS;
            if (Character.isHighSurrogate(heading.charAt(end - 1))) end--;
            heading = heading.substring(0, end);
        }
        // 검색용 문맥만 추가한다. 인용할 content와 원문의 줄 범위는 변경하지 않는다.
        return "자료 제목: "
                + title
                + (heading.isBlank() ? "" : "\n제목 경로: " + heading)
                + "\n\n"
                + chunk.content();
    }
}
