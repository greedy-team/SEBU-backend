package com.sebu.backend.news;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.news.NewsModels.Analysis;
import com.sebu.backend.news.NewsModels.Candidate;
import com.sebu.backend.news.NewsModels.Result;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Component
@Profile("ai-local")
@ConditionalOnProperty(name = "app.news.enabled", havingValue = "true")
class ClaudeNewsClient {
    private static final MediaType JSON = MediaType.get("application/json");
    private static final String URL = "https://api.anthropic.com/v1/messages";
    private final ObjectMapper json;
    private final NewsSettings settings;
    private final OkHttpClient http;
    private final String prompt;
    private final String illustrationPrompt;
    private final JsonNode schema;
    private final JsonNode illustrationSchema;

    ClaudeNewsClient(ObjectMapper json, NewsSettings settings) {
        this.json = json;
        this.settings = settings;
        this.http = new OkHttpClient.Builder()
                .callTimeout(settings.timeout()).readTimeout(settings.timeout())
                .followRedirects(false).retryOnConnectionFailure(false).build();
        this.prompt = resource("/news/claude-system-prompt.txt");
        this.illustrationPrompt = resource("/news/claude-illustration-prompt.txt");
        try {
            this.schema = json.readTree(resource("/news/claude-output-schema.json"));
            this.illustrationSchema = json.readTree(resource("/news/claude-illustration-schema.json"));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    void requireConfigured() {
        if (settings.anthropicApiKey() == null || settings.anthropicApiKey().isBlank()
                || settings.anthropicModel() == null || settings.anthropicModel().isBlank()) {
            throw new NewsFailure(HttpStatus.SERVICE_UNAVAILABLE, "NEWS_LLM_UNAVAILABLE", "로컬 백엔드에 ANTHROPIC_API_KEY와 ANTHROPIC_MODEL을 설정해 주세요.");
        }
    }

    Result analyze(String originalTitle, List<String> paragraphs, List<Candidate> candidates) {
        var numberedText = new LinkedHashMap<Integer, String>();
        for (int index = 0; index < paragraphs.size(); index++) {
            numberedText.put(index + 1, paragraphs.get(index));
        }
        String catalog = candidates.stream().map(candidate -> candidate.id() + " = " + candidate.name())
                .collect(Collectors.joining("\n"));
        var completion = request(prompt, Map.of("originalTitle", originalTitle,
                "originalParagraphs", numberedText, "researchFieldCandidates", catalog), schema, 1800);
        try {
            var analysis = json.readerFor(Analysis.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .<Analysis>readValue(completion.text());
            var usage = completion.message().path("usage");
            return new Result(analysis, completion.message().path("model").asText(settings.anthropicModel()),
                    completion.elapsedMs(), usage.path("input_tokens").asLong(), usage.path("output_tokens").asLong());
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw NewsFailure.invalidAnalysis();
        }
    }

    record Illustration(String svg, long elapsedMs, long inputTokens, long outputTokens) {}

    Illustration illustrate(String title, List<String> keywords) {
        return illustrate(title, keywords, usage -> {});
    }

    record Usage(String model, long elapsedMs, long inputTokens, long outputTokens) {}

    Illustration illustrate(String title, List<String> keywords, Consumer<Usage> onUsage) {
        var completion = request(illustrationPrompt, Map.of("originalTitle", title, "keywords", keywords),
                illustrationSchema, 1200, onUsage);
        try {
            var output = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(completion.text());
            String svg = renderKeywordIllustration(output, keywords);
            var usage = completion.message().path("usage");
            return new Illustration(svg, completion.elapsedMs(), usage.path("input_tokens").asLong(),
                    usage.path("output_tokens").asLong());
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw NewsFailure.invalidAnalysis();
        }
    }

    static String renderKeywordIllustration(JsonNode output, List<String> keywords) {
        if (output == null || !keywords.contains(output.path("visualKeyword").asText(""))) {
            throw NewsFailure.invalidAnalysis("일러스트의 주제가 기사 키워드와 일치하지 않습니다.");
        }
        String svg = NewsIllustration.render(output.path("illustration"));
        if (svg == null) throw NewsFailure.invalidAnalysis("기사 일러스트를 구성하지 못했습니다.");
        return svg;
    }

    private record Completion(JsonNode message, String text, long elapsedMs) {}

    private Completion request(String system, Map<String, ?> data, JsonNode outputSchema, int maxTokens) {
        return request(system, data, outputSchema, maxTokens, usage -> {});
    }

    private Completion request(String system, Map<String, ?> data, JsonNode outputSchema, int maxTokens,
                               Consumer<Usage> onUsage) {
        requireConfigured();
        long started = System.nanoTime();
        try {
            var payload = Map.of("model", settings.anthropicModel(), "max_tokens", maxTokens,
                    "system", system, "messages", List.of(Map.of("role", "user", "content", json.writeValueAsString(data))),
                    "output_config", Map.of("format", Map.of("type", "json_schema", "schema", outputSchema)));
            var request = new Request.Builder().url(URL).header("x-api-key", settings.anthropicApiKey())
                    .header("anthropic-version", "2023-06-01")
                    .post(RequestBody.create(json.writeValueAsString(payload), JSON)).build();
            try (var response = http.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    throw new NewsFailure(HttpStatus.SERVICE_UNAVAILABLE, "NEWS_LLM_UNAVAILABLE",
                            "Claude 호출에 실패했습니다. 모델 ID, API 키, 호출 한도와 연결 상태를 확인해 주세요. (HTTP " + response.code() + ")");
                }
                byte[] bytes = response.body().byteStream().readNBytes(131_073);
                if (bytes.length > 131_072) throw NewsFailure.invalidAnalysis();
                var message = json.readTree(bytes);
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                if (message != null && message.path("usage").path("input_tokens").canConvertToLong()
                        && message.path("usage").path("output_tokens").canConvertToLong()) {
                    var usage = message.path("usage");
                    onUsage.accept(new Usage(message.path("model").asText(settings.anthropicModel()), elapsed,
                            usage.path("input_tokens").longValue(), usage.path("output_tokens").longValue()));
                }
                if (message == null || !"end_turn".equals(message.path("stop_reason").asText())) {
                    throw NewsFailure.invalidAnalysis("Claude가 구조화 응답을 정상 종료하지 않았습니다.");
                }
                var content = message.path("content");
                if (!content.isArray() || content.size() != 1 || !"text".equals(content.get(0).path("type").asText())) {
                    throw NewsFailure.invalidAnalysis();
                }
                return new Completion(message, content.get(0).path("text").asText(),
                        elapsed);
            }
        } catch (InterruptedIOException exception) {
            throw new NewsFailure(HttpStatus.GATEWAY_TIMEOUT, "NEWS_LLM_TIMEOUT", "Claude 응답 대기 시간이 초과됐습니다.");
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw NewsFailure.invalidAnalysis();
        } catch (IOException exception) {
            throw new NewsFailure(HttpStatus.SERVICE_UNAVAILABLE, "NEWS_LLM_UNAVAILABLE", "Claude API에 연결하지 못했습니다.");
        }
    }

    private static String resource(String location) {
        try (var stream = ClaudeNewsClient.class.getResourceAsStream(location)) {
            if (stream == null) throw new IllegalStateException("Missing news resource " + location);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
