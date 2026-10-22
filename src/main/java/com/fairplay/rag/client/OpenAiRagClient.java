package com.fairplay.rag.client;

import static com.fairplay.rag.client.RagProviderFailure.Kind.*;

import com.fairplay.rag.config.RagProperties;
import com.fairplay.rag.service.RagPrompt;
import com.openai.errors.OpenAIInvalidDataException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;

import lombok.RequiredArgsConstructor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.stereotype.Component;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class OpenAiRagClient {
    private static final Logger log = LoggerFactory.getLogger(OpenAiRagClient.class);
    public static final int DIMENSIONS = 512;
    public static final String EMBEDDING_MODEL = "text-embedding-3-small";
    private final RagProperties properties;
    private final RagPrompt prompt;
    private volatile Models models;

    private synchronized Models models() {
        if (models == null) {
            if (!properties.isAvailable())
                throw new RagProviderFailure(UNAVAILABLE, false, Duration.ZERO, null);
            var embedding =
                    OpenAiEmbeddingModel.builder()
                            .options(
                                    OpenAiEmbeddingOptions.builder()
                                            .baseUrl(properties.getBaseUrl())
                                            .apiKey(properties.getOpenaiApiKey())
                                            .model(EMBEDDING_MODEL)
                                            .dimensions(DIMENSIONS)
                                            .maxRetries(0)
                                            .timeout(Duration.ofSeconds(10))
                                            .build())
                            .build();
            var chat =
                    ChatClient.builder(
                                    OpenAiChatModel.builder()
                                            .options(chatOptions(Duration.ofSeconds(30)).build())
                                            .build())
                            .defaultSystem(prompt.instructions())
                            .build();
            models = new Models(embedding, chat);
        }
        return models;
    }

    public List<float[]> embed(List<String> texts, Duration timeout) {
        long started = System.nanoTime();
        try {
            var embedding = models().embedding();
            var options =
                    OpenAiEmbeddingOptions.builder()
                            .from(embedding.getOptions())
                            .timeout(timeout)
                            .build();
            var response = embedding.call(new EmbeddingRequest(texts, options));
            if (!EMBEDDING_MODEL.equals(response.getMetadata().getModel())
                    || response.getResults().size() != texts.size())
                throw RagProviderFailure.invalid();
            Map<Integer, float[]> vectors = new HashMap<>();
            for (var result : response.getResults()) {
                float[] vector = result.getOutput();
                if (result.getIndex() < 0
                        || result.getIndex() >= texts.size()
                        || vectors.containsKey(result.getIndex())
                        || vector.length != DIMENSIONS) throw RagProviderFailure.invalid();
                double squared = 0;
                for (float value : vector) {
                    if (!Float.isFinite(value)) throw RagProviderFailure.invalid();
                    squared += (double) value * value;
                }
                if (squared == 0) throw RagProviderFailure.invalid();
                vectors.put(result.getIndex(), vector);
            }
            log.info(
                    "RAG embedding count={} inputTokens={} elapsedMs={}",
                    texts.size(),
                    response.getMetadata().getUsage().getPromptTokens(),
                    (System.nanoTime() - started) / 1000000);
            return java.util.stream.IntStream.range(0, texts.size())
                    .mapToObj(vectors::get)
                    .toList();
        } catch (RuntimeException failure) {
            throw translate(failure);
        }
    }

    public String answer(String body, Duration timeout) {
        long started = System.nanoTime();
        try {
            var response =
                    models().chat()
                            .prompt()
                            .options(chatOptions(timeout))
                            .user(body)
                            .call()
                            .chatResponse();
            if (response == null
                    || response.getResults().size() != 1
                    || !"stop"
                            .equalsIgnoreCase(response.getResult().getMetadata().getFinishReason())
                    || !response.getResult()
                            .getOutput()
                            .getMetadata()
                            .getOrDefault("refusal", "")
                            .toString()
                            .isBlank()
                    || response.getResult().getOutput().getText().isBlank())
                throw RagProviderFailure.invalid();
            log.info(
                    "RAG generation inputTokens={} outputTokens={} elapsedMs={}",
                    response.getMetadata().getUsage().getPromptTokens(),
                    response.getMetadata().getUsage().getCompletionTokens(),
                    (System.nanoTime() - started) / 1000000);
            return response.getResult().getOutput().getText();
        } catch (RuntimeException failure) {
            throw translate(failure);
        }
    }

    private OpenAiChatOptions.Builder chatOptions(Duration timeout) {
        return OpenAiChatOptions.builder()
                .baseUrl(properties.getBaseUrl())
                .apiKey(properties.getOpenaiApiKey())
                .model("gpt-6-luna")
                .reasoningEffort("none")
                .maxCompletionTokens(1024)
                .store(false)
                .maxRetries(0)
                .timeout(timeout)
                .responseFormat(
                        OpenAiChatModel.ResponseFormat.builder()
                                .jsonSchema(prompt.schema())
                                .strict(true)
                                .build());
    }

    private RagProviderFailure translate(RuntimeException failure) {
        if (failure instanceof RagProviderFailure known) return known;
        if (failure instanceof OpenAIServiceException service) {
            int status = service.statusCode();
            Duration retryAfter = Duration.ZERO;
            String header = service.headers().values("retry-after").stream().findFirst().orElse("");
            try {
                retryAfter = Duration.ofSeconds(Math.max(0, Long.parseLong(header)));
            } catch (NumberFormatException notSeconds) {
                try {
                    var retryAt =
                            ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
                                    .toInstant();
                    retryAfter = Duration.between(Instant.now(), retryAt);
                    if (retryAfter.isNegative()) retryAfter = Duration.ZERO;
                } catch (DateTimeParseException invalidDate) {
                    /* 제공자 지연 안내가 없으면 기본 지연을 사용한다. */
                }
            }
            return new RagProviderFailure(
                    UNAVAILABLE, status == 429 || status >= 500, retryAfter, failure);
        }
        Throwable cause = failure;
        while (cause != null) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException)
                return new RagProviderFailure(TIMEOUT, false, Duration.ZERO, failure);
            cause = cause.getCause();
        }
        if (failure instanceof OpenAIInvalidDataException)
            return new RagProviderFailure(INVALID_RESPONSE, false, Duration.ZERO, failure);
        return new RagProviderFailure(
                UNAVAILABLE, failure instanceof OpenAIIoException, Duration.ZERO, failure);
    }

    private record Models(OpenAiEmbeddingModel embedding, ChatClient chat) {}
}
