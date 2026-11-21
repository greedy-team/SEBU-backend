package com.sebu.backend.news;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@Profile("ai-local")
@ConditionalOnProperty(prefix = "app.news", name = {"enabled", "daily-import-enabled"}, havingValue = "true")
class NewsArticleCatalog {
    static final String SEOUL = "Asia/Seoul";
    static final int MAX_ARTICLES = 3;
    private static final int MAX_PAGE_ATTEMPTS = 3;
    private static final int MAX_RESPONSE_BYTES = 128 * 1024;
    private static final HttpUrl POSTS = HttpUrl.get("https://360info.org/wp-json/wp/v2/posts");
    private final ObjectMapper json;
    private final OkHttpClient http = NewsSourceHttp.createClient();

    NewsArticleCatalog(ObjectMapper json) {
        this.json = json;
    }

    record Post(String link, @JsonProperty("date_gmt") String publishedGmt) {}
    record CatalogPage(List<Post> posts, int totalPages) {}
    record ArticleLink(String url, Instant publishedAt) {}

    List<ArticleLink> latestOn(LocalDate seoulDay) {
        var zone = ZoneId.of(SEOUL);
        var start = seoulDay.atStartOfDay(zone);
        var end = seoulDay.plusDays(1).atStartOfDay(zone);
        var urls = new HashMap<String, Instant>();
        int number = 1;
        CatalogPage page;
        do {
            // WordPress uses an exclusive `after` and second-precision post dates.
            page = fetchPageWithRetry(start.minusSeconds(1).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                    end.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), number);
            for (var post : page.posts()) {
                addEligible(post, start.toInstant(), end.toInstant(), urls);
            }
            number++;
        } while (number <= page.totalPages() && urls.size() < MAX_ARTICLES);

        return urls.entrySet().stream()
                .sorted(Map.Entry.<String, Instant>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(MAX_ARTICLES)
                .map(entry -> new ArticleLink(entry.getKey(), entry.getValue()))
                .toList();
    }

    private CatalogPage fetchPageWithRetry(String after, String before, int number) {
        for (int attempt = 1; ; attempt++) {
            try {
                return fetchPage(after, before, number);
            } catch (NewsFailure failure) {
                if (failure.status != HttpStatus.SERVICE_UNAVAILABLE || attempt == MAX_PAGE_ATTEMPTS
                        || Thread.currentThread().isInterrupted()) throw failure;
                try {
                    Thread.sleep(Duration.ofSeconds(attempt));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw failure;
                }
            }
        }
    }

    private void addEligible(Post post, Instant start, Instant end, Map<String, Instant> urls) {
        if (post == null || post.publishedGmt() == null) return;
        try {
            var published = LocalDateTime.parse(post.publishedGmt()).toInstant(ZoneOffset.UTC);
            if (published.isBefore(start) || !published.isBefore(end)) return;
            var url = NewsSource.canonicalUrl(NewsSource.validate(post.link()));
            if (NewsSource.PREVIEW_URL.equals(url)) return;
            urls.merge(url, published, (previous, current) -> previous.isAfter(current) ? previous : current);
        } catch (DateTimeParseException | NewsFailure ignored) {
            // Skip an unusable entry so an unrelated post can still be imported.
        }
    }

    CatalogPage fetchPage(String after, String before, int number) {
        var url = POSTS.newBuilder()
                .addQueryParameter("after", after)
                .addQueryParameter("before", before)
                .addQueryParameter("page", Integer.toString(number))
                .addQueryParameter("per_page", "20")
                .addQueryParameter("orderby", "date")
                .addQueryParameter("order", "desc")
                .addQueryParameter("_fields", "link,date_gmt")
                .build();
        var request = new Request.Builder().url(url)
                .header("User-Agent", "SEBU-LocalNews/1.0")
                .header("Accept", "application/json")
                .build();
        try (var response = http.newCall(request).execute()) {
            var body = response.body();
            if (response.code() == 408 || response.code() >= 500) {
                throw unavailable(HttpStatus.SERVICE_UNAVAILABLE);
            }
            if (!response.isSuccessful() || body == null || body.contentType() == null
                    || !body.contentType().subtype().equalsIgnoreCase("json")) throw unavailable(HttpStatus.BAD_GATEWAY);
            var bytes = body.byteStream().readNBytes(MAX_RESPONSE_BYTES + 1);
            if (bytes.length > MAX_RESPONSE_BYTES) throw unavailable(HttpStatus.BAD_GATEWAY);
            List<Post> posts = json.readerForListOf(Post.class).readValue(bytes);
            if (posts == null) throw unavailable(HttpStatus.BAD_GATEWAY);
            String pages = response.header("X-WP-TotalPages");
            return new CatalogPage(posts, pages == null ? number : Integer.parseInt(pages));
        } catch (JsonProcessingException | NumberFormatException exception) {
            throw unavailable(HttpStatus.BAD_GATEWAY);
        } catch (IOException exception) {
            throw unavailable(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private NewsFailure unavailable(HttpStatus status) {
        return new NewsFailure(status, "NEWS_CATALOG_UNAVAILABLE",
                "360info 기사 목록을 확인하지 못했습니다.");
    }
}
