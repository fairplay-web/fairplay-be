package com.fairplay.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.dto.AiEvaluationResponse.CriterionCode;
import com.fairplay.ai.dto.AiEvaluationResponse.Status;
import com.fairplay.ai.dto.AiEvaluationResponse.SourceType;
import com.fairplay.eval.EvaluationSamples.PreparedSample;
import com.fairplay.ai.service.EvaluationResultValidator.ValidatedResult;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class EvaluationRunReport {
    record CallResult(String sampleId, String phase, int repetition, String startedAt, long elapsedMillis,
                      JsonNode modelOutput, ValidatedResult result, String errorCode) {}

    private final ObjectMapper mapper;
    private final Path directory;
    private final Map<String, Object> settings = new LinkedHashMap<>();
    private final List<CallResult> calls = new ArrayList<>();
    private final List<Map<String, Object>> textQuotes = new ArrayList<>();
    private final int plannedCalls;
    private String stopReason;

    EvaluationRunReport(ObjectMapper mapper, String model, Duration timeout, int maxOutputTokens,
            long maxInputBytes, int plannedCalls) throws IOException {
        this.mapper = mapper;
        this.plannedCalls = plannedCalls;
        Instant now = Instant.now();
        String name = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC).format(now)
                + "-" + UUID.randomUUID().toString().substring(0, 8);
        directory = Path.of("evals/ai-consistency/results", name);
        Files.createDirectories(directory);
        settings.put("startedAt", now.toString());
        settings.put("model", model);
        settings.put("reasoningEffort", "medium");
        settings.put("pdfDetail", "low");
        settings.put("maxOutputTokens", maxOutputTokens);
        settings.put("requestTimeoutMillis", timeout.toMillis());
        settings.put("maxInputBytes", maxInputBytes);
        settings.put("plannedCalls", plannedCalls);
        copyResource("ai/task-quality.txt", "task-quality.txt");
        copyResource("ai/task-quality-schema.json", "task-quality-schema.json");
        Files.copy(Path.of("evals/ai-consistency/reference.json"), directory.resolve("reference.json"));
        save();
    }

    private void copyResource(String resource, String filename) throws IOException {
        try (InputStream input = EvaluationRunReport.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) throw new IOException("평가 기준·스키마 리소스를 읽을 수 없습니다.");
            Files.copy(input, directory.resolve(filename));
        }
    }

    int plannedCalls() { return plannedCalls; }
    int callCount() { return calls.size(); }
    Path directory() { return directory; }
    ValidatedResult lastResult() { return calls.get(calls.size() - 1).result(); }
    void stop(String reason) { stopReason = reason; }

    void add(String sampleId, String phase, int repetition, Instant startedAt,
            JsonNode output, ValidatedResult result, String errorCode) throws IOException {
        calls.add(new CallResult(sampleId, phase, repetition, startedAt.toString(),
                Duration.between(startedAt, Instant.now()).toMillis(), output, result, errorCode));
        save();
    }

    void saveRejectedModelOutput(String sampleId, int repetition, String response) throws IOException {
        Files.writeString(directory.resolve(sampleId + "-" + repetition + "-rejected.txt"), response, StandardCharsets.UTF_8);
    }

    void inspectTextQuotes(PreparedSample sample, String phase, int repetition, String response) {
        JsonNode output;
        try { output = mapper.readTree(response); }
        catch (JsonProcessingException exception) { return; }
        if (output == null) return;
        for (JsonNode criterion : output.path("criteria")) {
            for (JsonNode evidence : criterion.path("evidence")) {
                if (!evidence.path("kind").asText().equals("TEXT_QUOTE")
                        || !evidence.path("sourceType").asText().equals("TEXT")) continue;
                var source = sample.input().sources().stream().filter(item -> item.type() == SourceType.TEXT
                        && item.id().equals(evidence.path("deliverableId").asLong())).findFirst();
                String quote = evidence.path("quote").asText("");
                boolean matches = source.isPresent() && !quote.isBlank()
                        && source.get().text().replace("\r\n", "\n").replace('\r', '\n')
                        .contains(quote.replace("\r\n", "\n").replace('\r', '\n'));
                textQuotes.add(Map.of("sampleId", sample.id(), "phase", phase, "repetition", repetition,
                        "criterion", criterion.path("code").asText(), "deliverableId", evidence.path("deliverableId").asLong(),
                        "quote", quote, "matches", matches));
            }
        }
    }

    void save() throws IOException {
        Map<String, Object> report = new LinkedHashMap<>(settings);
        report.put("updatedAt", Instant.now().toString());
        report.put("actualCalls", callCount());
        report.put("finishedPlannedCalls", callCount() == plannedCalls && stopReason == null);
        report.put("stopReason", stopReason);
        report.put("calls", calls);
        mapper.writerWithDefaultPrettyPrinter().writeValue(directory.resolve("results.json").toFile(), report);
        Files.writeString(directory.resolve("results.csv"), csv(), StandardCharsets.UTF_8);
        mapper.writerWithDefaultPrettyPrinter().writeValue(directory.resolve("summary.json").toFile(), summaries());
        long matchedQuotes = textQuotes.stream().filter(quote -> Boolean.TRUE.equals(quote.get("matches"))).count();
        mapper.writerWithDefaultPrettyPrinter().writeValue(directory.resolve("text-quote-audit.json").toFile(),
                Map.of("scope", "smoke and repeat, including rejected outputs; line endings normalized only",
                        "total", textQuotes.size(), "matched", matchedQuotes,
                        "mismatched", textQuotes.size() - matchedQuotes, "quotes", textQuotes));
    }

    private String csv() {
        StringBuilder content = new StringBuilder("sampleId,phase,repetition,status,errorCode,score,elapsedMillis");
        for (CriterionCode code : CriterionCode.values()) content.append(',').append(code).append("_level");
        content.append('\n');
        for (CallResult call : calls) {
            List<String> values = new ArrayList<>(List.of(call.sampleId(), call.phase(), String.valueOf(call.repetition()),
                    call.result() == null ? "TECHNICAL_ERROR" : call.result().status().name(),
                    call.errorCode() == null ? "" : call.errorCode(),
                    call.result() == null || call.result().score() == null ? "" : call.result().score().toPlainString(),
                    String.valueOf(call.elapsedMillis())));
            for (CriterionCode code : CriterionCode.values()) {
                Integer level = level(call, code);
                values.add(level == null ? "" : level.toString());
            }
            content.append(String.join(",", values)).append('\n');
        }
        return content.toString();
    }

    private List<Map<String, Object>> summaries() throws IOException {
        List<JsonNode> references = mapper.readValue(directory.resolve("reference.json").toFile(), new TypeReference<>() {});
        List<Map<String, Object>> summaries = new ArrayList<>();
        for (JsonNode reference : references) {
            String sampleId = reference.path("id").asText();
            List<CallResult> repetitions = calls.stream()
                    .filter(call -> call.phase().equals("repeat") && call.sampleId().equals(sampleId)).toList();
            if (repetitions.isEmpty()) continue;
            List<String> flags = new ArrayList<>();
            List<BigDecimal> scores = repetitions.stream().filter(call -> call.result() != null)
                    .map(call -> call.result().score()).filter(score -> score != null).toList();
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("sampleId", sampleId);
            summary.put("expectedStatus", reference.path("expectedStatus").asText());
            summary.put("repeatedCalls", repetitions.size());
            summary.put("completeRepetitions", repetitions.size() == 3 && repetitions.stream().allMatch(call -> call.result() != null));
            summary.put("statuses", repetitions.stream()
                    .map(call -> call.result() == null ? "TECHNICAL_ERROR" : call.result().status().name()).distinct().toList());
            summary.put("scoreMin", scores.stream().min(BigDecimal::compareTo).orElse(null));
            summary.put("scoreMax", scores.stream().max(BigDecimal::compareTo).orElse(null));
            if (scores.size() > 1) {
                BigDecimal range = scores.stream().max(BigDecimal::compareTo).orElseThrow()
                        .subtract(scores.stream().min(BigDecimal::compareTo).orElseThrow());
                summary.put("scoreSpread", range);
                if (range.compareTo(BigDecimal.TEN) > 0) flags.add("반복 총점 범위가 10점 초과");
            }
            Map<String, Object> criterionRanges = new LinkedHashMap<>();
            for (CriterionCode code : CriterionCode.values()) {
                List<Integer> levels = repetitions.stream().map(call -> level(call, code)).filter(value -> value != null).toList();
                if (!levels.isEmpty()) {
                    int minimum = levels.stream().min(Integer::compareTo).orElseThrow();
                    int maximum = levels.stream().max(Integer::compareTo).orElseThrow();
                    criterionRanges.put(code.name(), Map.of("min", minimum, "max", maximum));
                    if (maximum - minimum >= 2) flags.add(code + " 반복 수준 범위가 2 이상");
                    else if (maximum > minimum) flags.add(code + " 반복 수준 1단계 차이: 근거 검토");
                }
            }
            for (CallResult call : repetitions) checkReference(reference, call, flags);
            summary.put("criterionRanges", criterionRanges);
            summary.put("reviewFlags", flags.stream().distinct().toList());
            summary.put("pairedWith", reference.path("pairedWith"));
            summary.put("requiredFindings", reference.path("requiredFindings"));
            summary.put("unverifiedFacts", reference.path("unverifiedFacts"));
            summaries.add(summary);
        }
        return summaries;
    }

    private void checkReference(JsonNode reference, CallResult call, List<String> flags) {
        if (call.result() == null) {
            flags.add("기술 오류: " + call.errorCode());
            return;
        }
        if (!call.result().status().name().equals(reference.path("expectedStatus").asText())) flags.add("예상 상태와 다름");
        if (call.result().status() == Status.NEEDS_REVIEW
                && !call.result().failureCode().name().equals(reference.path("expectedFailureCode").asText())) {
            flags.add("예상 판독 불가 사유와 다름");
        }
        for (JsonNode criterion : reference.path("criteria")) {
            CriterionCode code = CriterionCode.valueOf(criterion.path("code").asText());
            Integer actual = level(call, code);
            if (actual != null && (actual < criterion.path("levelRange").path("min").asInt()
                    || actual > criterion.path("levelRange").path("max").asInt())) {
                flags.add(code + " 사람 참고 범위 밖: 근거 검토");
            }
        }
    }

    private Integer level(CallResult call, CriterionCode code) {
        if (call.modelOutput() == null) return null;
        for (JsonNode criterion : call.modelOutput().path("criteria")) {
            if (criterion.path("code").asText().equals(code.name()) && criterion.path("level").isInt()) {
                return criterion.path("level").intValue();
            }
        }
        return null;
    }
}
