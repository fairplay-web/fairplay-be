package com.fairplay.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.client.EvaluationInput;
import com.fairplay.ai.client.OpenAiEvaluationClient;
import com.fairplay.ai.dto.AiEvaluationResponse.SourceType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class EvaluationSamples {
    record Sample(String id, String title, String description, List<SourceFile> sources) {}
    record SourceFile(Long id, SourceType type, String contentPath, String filename, String contentType) {}
    record PreparedSample(String id, EvaluationInput input) {}

    private EvaluationSamples() {}

    static List<PreparedSample> load(Path directory, long maxInputBytes) throws IOException {
        if (maxInputBytes < 1 || maxInputBytes > 104857600) {
            throw new IllegalArgumentException("AI 입력 한도는 1 byte~100 MiB이어야 합니다.");
        }
        ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        List<Sample> samples = mapper.readValue(directory.resolve("inputs.json").toFile(), new TypeReference<>() {});
        if (samples == null || samples.isEmpty() || samples.size() > 50) {
            throw new IllegalArgumentException("입력은 1~50개 샘플이어야 합니다.");
        }
        Set<String> sampleIds = new HashSet<>();
        List<PreparedSample> prepared = new ArrayList<>();
        for (Sample sample : samples) {
            if (sample == null || sample.id() == null || !sample.id().matches("[a-z0-9-]+")
                    || !sampleIds.add(sample.id()) || sample.title() == null || sample.title().isBlank()
                    || sample.description() == null || sample.description().isBlank()
                    || sample.sources() == null || sample.sources().isEmpty() || sample.sources().size() > 10) {
                throw new IllegalArgumentException("샘플 ID·제목·설명·산출물 목록을 확인해주세요.");
            }
            prepared.add(new PreparedSample(sample.id(), prepareInput(directory, sample, maxInputBytes)));
        }
        return List.copyOf(prepared);
    }

    private static EvaluationInput prepareInput(Path directory, Sample sample, long maxInputBytes) throws IOException {
        Path sourceDirectory = directory.resolve("deliverables").toRealPath();
        Set<Long> sourceIds = new HashSet<>();
        List<EvaluationInput.Source> sources = new ArrayList<>();
        long inputBytes = utf8Bytes(sample.title()) + utf8Bytes(sample.description());
        for (SourceFile source : sample.sources()) {
            if (source == null || source.id() == null || source.id() < 1 || !sourceIds.add(source.id())
                    || source.type() == null || source.contentPath() == null || source.contentPath().isBlank()) {
                throw new IllegalArgumentException("산출물 ID·타입·경로를 확인해주세요.");
            }
            Path path = directory.resolve(source.contentPath()).toRealPath();
            long size = Files.size(path);
            inputBytes += size;
            if (!path.startsWith(sourceDirectory) || !Files.isRegularFile(path) || size == 0
                    || size > 10485760 || inputBytes > maxInputBytes) {
                throw new IllegalArgumentException("산출물 경로·파일 크기·전체 입력 한도를 확인해주세요.");
            }
            if (source.type() == SourceType.TEXT) {
                String text = Files.readString(path, StandardCharsets.UTF_8);
                if (text.isBlank() || source.filename() != null || source.contentType() != null) {
                    throw new IllegalArgumentException("TEXT 원문·파일 메타데이터를 확인해주세요.");
                }
                sources.add(new EvaluationInput.Source(source.id(), source.type(), text, null, null, null));
            } else {
                requireSupportedFile(source);
                sources.add(new EvaluationInput.Source(source.id(), source.type(), null,
                        source.filename(), source.contentType(), Files.readAllBytes(path)));
            }
        }
        return new EvaluationInput(sample.title(), sample.description(), List.copyOf(sources));
    }

    private static void requireSupportedFile(SourceFile source) {
        if (source.filename() == null || source.filename().lastIndexOf('.') < 1
                || source.contentType() == null || source.contentType().isBlank()) {
            throw new IllegalArgumentException("FILE 이름·MIME 타입을 확인해주세요.");
        }
        String extension = source.filename().substring(source.filename().lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!OpenAiEvaluationClient.FILE_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("현재 평가 클라이언트가 지원하는 파일만 사용할 수 있습니다.");
        }
    }

    private static int utf8Bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
