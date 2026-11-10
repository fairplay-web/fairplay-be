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
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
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
import java.util.stream.IntStream;

@Component
@RequiredArgsConstructor
public class OpenAiRagClient {
    private static final Logger log = LoggerFactory.getLogger(OpenAiRagClient.class);
    public static final int DIMENSIONS = 512;
    public static final String EMBEDDING_MODEL = "text-embedding-3-small";
    public static final Duration EMBEDDING_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration GENERATION_TIMEOUT = Duration.ofSeconds(30);
    private static final String CHAT_MODEL = "gpt-6-luna";
    private static final int MAX_OUTPUT_TOKENS = 1024;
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
                                            .timeout(EMBEDDING_TIMEOUT)
                                            .build())
                            .build();
            var chat =
                    ChatClient.builder(
                                    OpenAiChatModel.builder()
                                            .options(chatOptions(GENERATION_TIMEOUT).build())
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
            List<float[]> embeddings = validateAndOrderEmbeddings(response, texts.size());
            log.info(
                    "RAG embedding count={} inputTokens={} elapsedMs={}",
                    texts.size(),
                    response.getMetadata().getUsage().getPromptTokens(),
                    (System.nanoTime() - started) / 1000000);
            return embeddings;
        } catch (RuntimeException failure) {
            throw classifyProviderFailure(failure);
        }
    }

    private List<float[]> validateAndOrderEmbeddings(EmbeddingResponse response, int inputCount) {
        if (!EMBEDDING_MODEL.equals(response.getMetadata().getModel())
                || response.getResults().size() != inputCount) throw RagProviderFailure.invalid();
        Map<Integer, float[]> embeddingsByIndex = new HashMap<>();
        for (var result : response.getResults()) {
            int inputIndex = result.getIndex();
            if (inputIndex < 0
                    || inputIndex >= inputCount
                    || embeddingsByIndex.containsKey(inputIndex))
                throw RagProviderFailure.invalid();
            float[] embedding = result.getOutput();
            requireValidEmbedding(embedding);
            embeddingsByIndex.put(inputIndex, embedding);
        }
        return IntStream.range(0, inputCount).mapToObj(embeddingsByIndex::get).toList();
    }

    private void requireValidEmbedding(float[] embedding) {
        if (embedding.length != DIMENSIONS) throw RagProviderFailure.invalid();
        double squaredNorm = 0;
        for (float value : embedding) {
            if (!Float.isFinite(value)) throw RagProviderFailure.invalid();
            squaredNorm += (double) value * value;
        }
        if (squaredNorm == 0) throw RagProviderFailure.invalid();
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
            String answer = readCompletedAnswer(response);
            log.info(
                    "RAG generation inputTokens={} outputTokens={} elapsedMs={}",
                    response.getMetadata().getUsage().getPromptTokens(),
                    response.getMetadata().getUsage().getCompletionTokens(),
                    (System.nanoTime() - started) / 1000000);
            return answer;
        } catch (RuntimeException failure) {
            throw classifyProviderFailure(failure);
        }
    }

    public String rerank(String instructions, String schema, String body, Duration timeout) {
        long started = System.nanoTime();
        try {
            var options = chatOptions(timeout).responseFormat(
                    OpenAiChatModel.ResponseFormat.builder().jsonSchema(schema).strict(true).build());
            var response = models().chat().prompt().system(instructions).options(options)
                    .user(body).call().chatResponse();
            String ranked = readCompletedAnswer(response);
            log.info("RAG rerank inputTokens={} outputTokens={} elapsedMs={}",
                    response.getMetadata().getUsage().getPromptTokens(),
                    response.getMetadata().getUsage().getCompletionTokens(),
                    (System.nanoTime() - started) / 1_000_000);
            return ranked;
        } catch (RuntimeException failure) {
            throw classifyProviderFailure(failure);
        }
    }

    public String contextualize(String instructions, String schema, String body, Duration timeout) {
        try {
            var options = chatOptions(timeout).responseFormat(
                    OpenAiChatModel.ResponseFormat.builder().jsonSchema(schema).strict(true).build());
            return readCompletedAnswer(models().chat().prompt().system(instructions).options(options)
                    .user(body).call().chatResponse());
        } catch (RuntimeException failure) {
            throw classifyProviderFailure(failure);
        }
    }

    private String readCompletedAnswer(ChatResponse response) {
        if (response == null || response.getResults().size() != 1)
            throw RagProviderFailure.invalid();
        var result = response.getResult();
        boolean completed = "stop".equalsIgnoreCase(result.getMetadata().getFinishReason());
        if (!completed) throw RagProviderFailure.invalid();
        boolean refused =
                !result.getOutput().getMetadata().getOrDefault("refusal", "").toString().isBlank();
        if (refused) throw RagProviderFailure.invalid();
        String answer = result.getOutput().getText();
        if (answer.isBlank()) throw RagProviderFailure.invalid();
        return answer;
    }

    private OpenAiChatOptions.Builder chatOptions(Duration timeout) {
        return OpenAiChatOptions.builder()
                .baseUrl(properties.getBaseUrl())
                .apiKey(properties.getOpenaiApiKey())
                .model(CHAT_MODEL)
                .reasoningEffort("none")
                .maxCompletionTokens(MAX_OUTPUT_TOKENS)
                .store(false)
                .maxRetries(0)
                .timeout(timeout)
                .responseFormat(
                        OpenAiChatModel.ResponseFormat.builder()
                                .jsonSchema(prompt.schema())
                                .strict(true)
                                .build());
    }

    private RagProviderFailure classifyProviderFailure(RuntimeException failure) {
        if (failure instanceof RagProviderFailure known) return known;
        if (failure instanceof OpenAIServiceException service) {
            int status = service.statusCode();
            String header = service.headers().values("retry-after").stream().findFirst().orElse("");
            return new RagProviderFailure(
                    UNAVAILABLE, status == 429 || status >= 500, parseRetryAfter(header), failure);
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

    private Duration parseRetryAfter(String header) {
        try {
            return Duration.ofSeconds(Math.max(0, Long.parseLong(header)));
        } catch (NumberFormatException notSeconds) {
            try {
                Instant retryAt =
                        ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
                                .toInstant();
                Duration delay = Duration.between(Instant.now(), retryAt);
                return delay.isNegative() ? Duration.ZERO : delay;
            } catch (DateTimeParseException invalidDate) {
                return Duration.ZERO;
            }
        }
    }

    private record Models(OpenAiEmbeddingModel embedding, ChatClient chat) {}
}
