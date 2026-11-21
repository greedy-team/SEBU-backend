package com.sebu.backend.news;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.news.NewsModels.Candidate;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.Proxy;
import java.time.Duration;
import java.util.List;

@Component
@Profile("ai-local")
@ConditionalOnProperty(name = "app.news.enabled", havingValue = "true")
class NewsEmbeddingClient {
    private static final String WORKER_URL = "http://127.0.0.1:18081/rank";
    private static final MediaType JSON = MediaType.get("application/json");
    private final ObjectMapper json;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(2))
            .readTimeout(Duration.ofSeconds(90))
            .callTimeout(Duration.ofSeconds(90))
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .build();

    NewsEmbeddingClient(ObjectMapper json) {
        this.json = json;
    }

    record RankRequest(String title, String body, List<Candidate> candidates) {}
    record RankedField(long id, double score) {}
    record Ranking(String model, String revision, double minimumScore, int candidateCount, String catalogSha256,
                   Long catalogBuildMs, long searchMs, int articleChunks, List<RankedField> matches) {}

    Ranking rank(String title, String body, List<Candidate> candidates) {
        try {
            var input = json.writeValueAsBytes(new RankRequest(title, body, candidates));
            var request = new Request.Builder().url(WORKER_URL).post(RequestBody.create(input, JSON)).build();
            try (var response = http.newCall(request).execute()) {
                var responseBody = response.body();
                if (!response.isSuccessful() || responseBody == null) throw unavailable();
                byte[] bytes = responseBody.byteStream().readNBytes(16_385);
                if (bytes.length > 16_384) throw invalidResponse();
                return json.readValue(bytes, Ranking.class);
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw invalidResponse();
        } catch (IOException error) {
            throw unavailable();
        }
    }

    private NewsFailure unavailable() {
        return new NewsFailure(HttpStatus.SERVICE_UNAVAILABLE, "NEWS_EMBEDDING_UNAVAILABLE",
                "로컬 임베딩 워커가 응답하지 않습니다. 워커 실행 상태를 확인해 주세요.");
    }

    static NewsFailure invalidResponse() {
        return new NewsFailure(HttpStatus.BAD_GATEWAY, "NEWS_EMBEDDING_INVALID_OUTPUT",
                "로컬 임베딩 워커의 응답 형식을 확인해 주세요.");
    }
}
