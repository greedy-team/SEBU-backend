package com.sebu.backend.mypage.recommendation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.global.logging.OperationalLog;
import com.sebu.backend.global.ai.StructuredLlm;
import org.springframework.beans.factory.annotation.Autowired;
import okhttp3.OkHttpClient;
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
    static final String PROMPT_VERSION = "lab-review-v5-private";
    private static final int MAX_RESPONSE_BYTES = 65_536;

    private final ObjectMapper json;
    private final StructuredLlm llm;
    private final OkHttpClient http;
    private final String prompt;
    private final JsonNode schema;

    ClaudeLaboratoryRecommendationClient(ObjectMapper json, String apiKey, String model, Duration timeout) throws IOException {
        this(json, new StructuredLlm("anthropic", "", "", apiKey, model), timeout);
    }

    @Autowired
    ClaudeLaboratoryRecommendationClient(ObjectMapper json, StructuredLlm llm,
            @Value("${app.laboratory-recommendation.timeout:45s}") Duration timeout) throws IOException {
        this.json = json;
        this.llm = llm;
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
        if (!llm.configured()) throw LaboratoryRecommendationFailure.unavailable();
        long started = System.nanoTime();
        try {
            var request = llm.request(json, prompt, Map.of("preference", selection, "candidates", candidates),
                    schema, 2400);
            try (var response = http.newCall(request).execute()) {
                if (response.code() == 429) throw rateLimited(response.header("Retry-After"));
                if (!response.isSuccessful() || response.body() == null) {
                    throw LaboratoryRecommendationFailure.unavailable();
                }
                byte[] bytes = response.body().byteStream().readNBytes(MAX_RESPONSE_BYTES + 1);
                if (bytes.length > MAX_RESPONSE_BYTES) throw LaboratoryRecommendationFailure.invalid();
                JsonNode message = json.readTree(bytes);
                String text = llm.completedText(message);
                if (text == null) throw LaboratoryRecommendationFailure.invalid();
                var answer = json.readerFor(GroundedLaboratoryAnswer.class)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                        .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                        .<GroundedLaboratoryAnswer>readValue(text);
                JsonNode usage = message.path("usage");
                OperationalLog.laboratoryRecommendationModel(message.path("model").asText(llm.model()), PROMPT_VERSION,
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
