package com.fairplay.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.client.OpenAiEvaluationClient;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.dto.AiEvaluationResponse.Status;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.service.EvaluationResultValidator;
import com.fairplay.eval.EvaluationSamples.PreparedSample;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import org.springframework.boot.convert.DurationStyle;

public final class AiConsistencyEval {
    private static final Path SAMPLE_DIRECTORY = Path.of("evals/ai-consistency");
    private static final int REPEAT_COUNT = 3;

    private AiConsistencyEval() {}

    public static void main(String[] arguments) throws IOException {
        Options options = Options.parse(arguments);
        Properties environmentFile = loadEnvironmentFile();
        long maxInputBytes = Long.parseLong(setting(environmentFile, "AI_MAX_INPUT_BYTES", "10485760"));
        List<PreparedSample> samples = EvaluationSamples.load(SAMPLE_DIRECTORY, maxInputBytes);
        PreparedSample smokeSample = samples.get(0);
        if (!options.sampleIds().isEmpty()) {
            Set<String> availableIds = new HashSet<>(samples.stream().map(PreparedSample::id).toList());
            if (!availableIds.containsAll(options.sampleIds())) {
                throw new IllegalArgumentException("--samples에 입력 목록에 없는 ID가 있습니다.");
            }
            samples = samples.stream().filter(sample -> options.sampleIds().contains(sample.id())).toList();
        }
        if (options.dryRun()) {
            System.out.printf("입력 점검 완료: %d개 샘플. 모델 호출·DB 접속 없음.%n", samples.size());
            samples.forEach(sample -> System.out.printf("%s: %d개 산출물%n", sample.id(), sample.input().sources().size()));
            return;
        }
        String model = options.model() == null ? setting(environmentFile, "AI_MODEL", "") : options.model();
        if (model.isBlank()) {
            throw new IllegalArgumentException("--model 또는 AI_MODEL에 실제 모델 식별자를 설정해주세요.");
        }
        String apiKey = setting(environmentFile, "OPENAI_API_KEY", "");
        Duration timeout = DurationStyle.detectAndParse(setting(environmentFile, "AI_REQUEST_TIMEOUT", "60s"));
        int maxOutputTokens = Integer.parseInt(setting(environmentFile, "OPENAI_MAX_OUTPUT_TOKENS", "8192"));
        AiEvaluationProperties properties = new AiEvaluationProperties(true, false, model,
                AiEvaluationProperties.TARGET_EXTENSIONS, maxInputBytes, timeout, timeout.plusSeconds(120));
        ObjectMapper mapper = new ObjectMapper();
        OpenAiEvaluationClient client = new OpenAiEvaluationClient(properties, mapper, apiKey, maxOutputTokens);
        EvaluationResultValidator validator = new EvaluationResultValidator(mapper);
        EvaluationRunReport report = new EvaluationRunReport(mapper, model, timeout, maxOutputTokens, maxInputBytes,
                options.smoke() ? 1 : (options.skipSmoke() ? 0 : 1) + samples.size() * REPEAT_COUNT);
        System.out.printf("실제 평가 시작: 모델 %s, 최대 %d회 호출, 자동 재시도 없음.%n", model, report.plannedCalls());
        try {
            if (!options.skipSmoke() && (!evaluate(smokeSample, "smoke", 0, client, validator, mapper, model, report)
                    || report.lastResult() == null || report.lastResult().status() != Status.COMPLETED)) {
                report.stop("연결 확인 실패 또는 첫 샘플 평가 미완료");
                throw new IllegalStateException("연결 확인에서 중단했습니다. 저장된 결과를 확인해주세요.");
            }
            if (options.smoke()) return;
            for (int repetition = 1; repetition <= REPEAT_COUNT; repetition++) {
                for (PreparedSample sample : samples) {
                    if (!evaluate(sample, "repeat", repetition, client, validator, mapper, model, report)) {
                        report.stop("기술 오류로 중단: " + sample.id());
                        throw new IllegalStateException("자동 재시도 없이 중단했습니다. 저장된 결과를 확인해주세요.");
                    }
                }
            }
        } finally {
            report.save();
            System.out.printf("결과 저장: %s%n", report.directory());
        }
    }

    private static boolean evaluate(PreparedSample sample, String phase, int repetition,
            OpenAiEvaluationClient client, EvaluationResultValidator validator, ObjectMapper mapper,
            String model, EvaluationRunReport report) throws IOException {
        Instant startedAt = Instant.now();
        String response = null;
        try {
            response = client.evaluate(sample.input(), model);
            report.inspectTextQuotes(sample, phase, repetition, response);
            var result = validator.validate(response, sample.input());
            report.add(sample.id(), phase, repetition, startedAt, mapper.readTree(response), result, null);
            System.out.printf("[%d/%d] %s #%d: %s / %s%n", report.callCount(), report.plannedCalls(),
                    sample.id(), repetition, result.status(), result.score());
            return true;
        } catch (EvaluationFailure failure) {
            // 제공자 오류 본문과 키는 저장하지 않고 서비스의 오류 코드만 기록한다.
            report.add(sample.id(), phase, repetition, startedAt, null, null, failure.code().name());
            if (response != null) report.saveRejectedModelOutput(sample.id(), repetition, response);
            System.out.printf("[%d/%d] %s #%d: 기술 오류 %s%n", report.callCount(), report.plannedCalls(),
                    sample.id(), repetition, failure.code());
            return response != null && failure.code() == FailureCode.OUTPUT_VALIDATION_FAILED && phase.equals("repeat");
        }
    }

    private static Properties loadEnvironmentFile() throws IOException {
        Properties values = new Properties();
        if (Files.exists(Path.of(".env"))) {
            try (Reader reader = Files.newBufferedReader(Path.of(".env"), StandardCharsets.UTF_8)) {
                values.load(reader);
            }
        }
        return values;
    }

    private static String setting(Properties values, String name, String defaultValue) {
        String environmentValue = System.getenv(name);
        return environmentValue == null ? values.getProperty(name, defaultValue) : environmentValue;
    }

    private record Options(boolean dryRun, boolean smoke, boolean skipSmoke, String model, Set<String> sampleIds) {
        private static Options parse(String[] arguments) {
            Set<String> seenOptions = new HashSet<>();
            String model = null;
            Set<String> sampleIds = Set.of();
            for (String argument : arguments) {
                String name = argument.contains("=") ? argument.substring(0, argument.indexOf('=')) : argument;
                if (!Set.of("--dry-run", "--smoke", "--skip-smoke", "--model", "--samples").contains(name) || !seenOptions.add(name)) {
                    throw new IllegalArgumentException("사용법: aiConsistencyEval --args='[--dry-run | --smoke | --skip-smoke] [--model=모델ID] [--samples=ID,ID]'");
                }
                if (Set.of("--dry-run", "--smoke", "--skip-smoke").contains(name) && !argument.equals(name)) {
                    throw new IllegalArgumentException("실행 모드에는 값을 지정할 수 없습니다.");
                }
                if (name.equals("--samples")) {
                    if (!argument.startsWith("--samples=")) throw new IllegalArgumentException("--samples=ID,ID 형식으로 지정해주세요.");
                    List<String> ids = Arrays.asList(argument.substring("--samples=".length()).split(",", -1));
                    if (ids.stream().anyMatch(id -> !id.matches("[a-z0-9-]+")) || new HashSet<>(ids).size() != ids.size()) {
                        throw new IllegalArgumentException("샘플 ID는 비어 있지 않고 중복되지 않아야 합니다.");
                    }
                    sampleIds = Set.copyOf(ids);
                }
                if (name.equals("--model")) {
                    if (!argument.startsWith("--model=")) {
                        throw new IllegalArgumentException("모델은 --model=모델ID 형식으로 지정해주세요.");
                    }
                    model = argument.substring("--model=".length());
                    if (model.isBlank() || model.chars().anyMatch(Character::isWhitespace)) {
                        throw new IllegalArgumentException("공백 없는 실제 모델 식별자를 입력해주세요.");
                    }
                }
            }
            List<String> options = Arrays.asList(arguments);
            if (options.stream().filter(option -> Set.of("--dry-run", "--smoke", "--skip-smoke").contains(option)).count() > 1) {
                throw new IllegalArgumentException("실행 모드는 하나만 지정해주세요.");
            }
            if (options.contains("--smoke") && !sampleIds.isEmpty()) {
                throw new IllegalArgumentException("--smoke는 고정 정상 샘플만 사용하므로 --samples와 함께 사용할 수 없습니다.");
            }
            return new Options(options.contains("--dry-run"), options.contains("--smoke"), options.contains("--skip-smoke"), model, sampleIds);
        }
    }
}
