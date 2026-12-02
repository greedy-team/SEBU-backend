package com.sebu.backend.mypage.recommendation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.global.logging.OperationalLog;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.sebu.backend.mypage.recommendation.LaboratoryPreferenceModels.Selection;
import static com.sebu.backend.mypage.recommendation.LaboratoryRecommendationModels.ModelAnswer;

@Component
@Profile("ai-local")
class ClaudeLaboratoryRecommendationClient {
    private static final MediaType JSON = MediaType.get("application/json");
    static final String PROMPT_VERSION = "lab-review-v5-private";
    private static final int MAX_RESPONSE_BYTES = 65_536;

    private final ObjectMapper json;
    private final String apiKey;
    private final String model;
    private final OkHttpClient http;
    private final String prompt;
    private final JsonNode schema;

    ClaudeLaboratoryRecommendationClient(ObjectMapper json, @Value("${app.news.anthropic-api-key:}") String apiKey,
                                          @Value("${app.news.anthropic-model:}") String model,
                                          @Value("${app.laboratory-recommendation.timeout:45s}") Duration timeout)
            throws IOException {
        this.json = json;
        this.apiKey = apiKey;
        this.model = model;
        http = new OkHttpClient.Builder().callTimeout(timeout).readTimeout(timeout)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build();
        prompt = new ClassPathResource("mypage/lab-recommendation-prompt.txt").getContentAsString(StandardCharsets.UTF_8);
        schema = json.readTree(new ClassPathResource("mypage/lab-recommendation-schema.json")
                .getContentAsString(StandardCharsets.UTF_8));
    }

    record CandidateInput(long laboratoryId, List<ReviewInput> reviews) {}
    record ReviewInput(long id, String researchIntensity, String compensation,
                       String atmosphere, List<String> tags, String content) {
        ReviewInput {
            content = ReviewDisclosure.shareableText(content);
        }

        @JsonProperty("sentences")
        Map<String, String> sentences() {
            var result = new java.util.LinkedHashMap<String, String>();
            for (String part : content.split("(?<=[.!?。])\\s+|\\R+")) {
                if (!part.isBlank()) result.put(Integer.toString(result.size() + 1), part.strip());
            }
            return result;
        }
    }

    ModelAnswer select(Selection selection, List<CandidateInput> candidates) {
        if (apiKey.isBlank() || model.isBlank()) throw LaboratoryRecommendationFailure.unavailable();
        long started = System.nanoTime();
        try {
            var payload = Map.of("model", model, "max_tokens", 2400, "system", prompt,
                    "messages", List.of(Map.of("role", "user", "content",
                            json.writeValueAsString(Map.of("preference", selection, "candidates", candidates)))),
                    "output_config", Map.of("format", Map.of("type", "json_schema", "schema", schema)));
            var request = new Request.Builder().url("https://api.anthropic.com/v1/messages")
                    .header("x-api-key", apiKey).header("anthropic-version", "2023-06-01")
                    .post(RequestBody.create(json.writeValueAsString(payload), JSON)).build();
            try (var response = http.newCall(request).execute()) {
                if (response.code() == 429) throw rateLimited(response.header("Retry-After"));
                if (!response.isSuccessful() || response.body() == null) {
                    throw LaboratoryRecommendationFailure.unavailable();
                }
                byte[] bytes = response.body().byteStream().readNBytes(MAX_RESPONSE_BYTES + 1);
                if (bytes.length > MAX_RESPONSE_BYTES) throw LaboratoryRecommendationFailure.invalid();
                JsonNode message = json.readTree(bytes);
                if (message == null || !"end_turn".equals(message.path("stop_reason").asText())) {
                    throw LaboratoryRecommendationFailure.invalid();
                }
                JsonNode content = message.path("content");
                if (!content.isArray() || content.size() != 1 || !"text".equals(content.get(0).path("type").asText())
                        || !content.get(0).path("text").isTextual()) {
                    throw LaboratoryRecommendationFailure.invalid();
                }
                var answer = json.readerFor(GroundedLaboratoryAnswer.class)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                        .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                        .<GroundedLaboratoryAnswer>readValue(content.get(0).path("text").textValue());
                JsonNode usage = message.path("usage");
                OperationalLog.laboratoryRecommendationModel(message.path("model").asText(model), PROMPT_VERSION,
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                        usage.path("input_tokens").asLong(), usage.path("output_tokens").asLong());
                if (answer == null) throw LaboratoryRecommendationFailure.invalid();
                return answer.verified(candidates);
            }
        } catch (InterruptedIOException exception) {
            throw LaboratoryRecommendationFailure.timeout();
        } catch (JsonProcessingException exception) {
            throw LaboratoryRecommendationFailure.invalid();
        } catch (IOException exception) {
            throw LaboratoryRecommendationFailure.unavailable();
        }
    }

    private LaboratoryRecommendationFailure rateLimited(String header) {
        int seconds = 60;
        if (header != null) {
            try {
                seconds = Math.max(1, Integer.parseInt(header.trim()));
            } catch (NumberFormatException ignored) {
                // Fall back to the local retry interval when a provider uses another format.
            }
        }
        return new LaboratoryRecommendationFailure(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED",
                "요청이 많습니다. 잠시 뒤 다시 시도해 주세요.", seconds);
    }
}
