package com.sebu.backend.news;

import com.sebu.backend.news.NewsModels.Image;
import com.sebu.backend.news.NewsModels.Source;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;

@Component
@Profile("ai-local")
@ConditionalOnProperty(name = "app.news.enabled", havingValue = "true")
class NewsSource {
    static final String PREVIEW_URL = "https://360info.org/sebu-local-preview/";
    static final String LICENSE = "https://creativecommons.org/licenses/by/4.0/";
    private static final int MAX_HTML_BYTES = 2_000_000;
    private static final int MAX_BODY_CHARS = 35_000;
    private static final DateTimeFormatter DISPLAY_DATE = DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH);

    private final OkHttpClient http = NewsSourceHttp.createClient();

    static URI validate(String input) {
        try {
            URI uri = URI.create(input.strip());
            String host = uri.getHost();
            String path = uri.getRawPath();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                    || !("360info.org".equalsIgnoreCase(host) || "www.360info.org".equalsIgnoreCase(host))
                    || uri.getUserInfo() != null || uri.getPort() != -1
                    || path == null || !path.matches("/[a-zA-Z0-9][a-zA-Z0-9-]{0,199}/?")) {
                throw NewsFailure.invalidUrl();
            }
            return URI.create("https://" + host.toLowerCase(Locale.ROOT) + path);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw NewsFailure.invalidUrl();
        }
    }

    static String canonicalUrl(URI validated) {
        return "https://360info.org" + validated.getPath().replaceFirst("/?$", "/");
    }

    static List<String> paragraphsOf(String body) {
        return body == null ? List.of() : body.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
    }

    Source fetch(URI initial) {
        URI target = initial;
        for (int redirect = 0; redirect <= 3; redirect++) {
            try (var response = http.newCall(new Request.Builder().url(target.toString())
                    .header("User-Agent", "SEBU-LocalNews/1.0").header("Accept", "text/html").build()).execute()) {
                if (response.isRedirect() && response.header("Location") != null) {
                    target = validate(target.resolve(response.header("Location")).toString());
                    continue;
                }
                if (!response.isSuccessful() || response.body() == null) throw upstream();
                var type = response.body().contentType();
                if (type == null || !type.toString().toLowerCase(Locale.ROOT).startsWith("text/html")) throw upstream();
                byte[] data = response.body().byteStream().readNBytes(MAX_HTML_BYTES + 1);
                if (data.length > MAX_HTML_BYTES) throw upstream();
                var parsed = Jsoup.parse(new java.io.ByteArrayInputStream(data), null, target.toString());
                return extract(parsed, target);
            } catch (java.io.InterruptedIOException exception) {
                throw new NewsFailure(HttpStatus.GATEWAY_TIMEOUT, "NEWS_SOURCE_TIMEOUT", "기사 수집 대기 시간이 초과됐습니다.");
            } catch (IOException exception) {
                throw upstream();
            } catch (IllegalArgumentException exception) {
                throw NewsFailure.invalidUrl();
            }
        }
        throw upstream();
    }

    private Source extract(Document document, URI target) {
        Element article = document.selectFirst("article.article");
        if (article == null) throw extraction();
        Element titleElement = article.selectFirst("h1.page-header__title");
        Element content = article.selectFirst(".main-copy");
        if (titleElement == null || content == null || titleElement.text().isBlank()) throw extraction();

        // Prefer the article's own attribution over a site-wide footer.
        boolean hasLicense = content.select("a[href]").stream().anyMatch(link -> LICENSE.equals(link.absUrl("href")));
        if (!hasLicense) {
            throw new NewsFailure(HttpStatus.UNPROCESSABLE_ENTITY, "NEWS_ARTICLE_NOT_USABLE", "기사 본문의 CC BY 4.0 표기를 확인할 수 없습니다.");
        }
        String body = content.select("p, h2, h3, li").stream()
                .filter(element -> element.parents().stream().noneMatch(parent -> parent.is("figure, aside, nav, form")))
                .map(Element::text)
                .takeWhile(line -> !line.toLowerCase(Locale.ROOT).startsWith("originally published under"))
                .filter(line -> !line.isBlank())
                .collect(java.util.stream.Collectors.joining("\n"));
        if (body.length() < 100 || body.length() > MAX_BODY_CHARS
                || body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 60_000) throw extraction();
        Element canonical = document.selectFirst("link[rel=canonical][href]");
        URI original = canonical == null ? target : validate(canonical.absUrl("href"));
        String url = canonicalUrl(original);
        var authors = article.select(".post-meta-authors strong").eachText().stream()
                .filter(name -> !name.isBlank()).distinct().toList();
        String title = titleElement.text();
        if (title.length() > 500) throw extraction();
        var published = publicationTime(document);
        return new Source(url, title, body, date(article, published), published == null ? null : published.toInstant(),
                "360info", authors, LICENSE, image(article), false);
    }

    private LocalDate date(Element article, OffsetDateTime published) {
        Element date = article.selectFirst(".article__date");
        if (date != null) {
            try {
                return LocalDate.parse(date.text().replaceFirst("(?i)^published on ", ""), DISPLAY_DATE);
            } catch (DateTimeParseException ignored) { /* Try machine-readable date. */ }
        }
        if (published != null) return published.toLocalDate();
        throw extraction();
    }

    private OffsetDateTime publicationTime(Document document) {
        Element metadata = document.selectFirst("meta[property=article:published_time]");
        if (metadata != null) {
            try {
                return OffsetDateTime.parse(metadata.attr("content"));
            } catch (DateTimeParseException ignored) { /* The displayed date can still be used. */ }
        }
        return null;
    }

    private Image image(Element article) {
        Element caption = article.selectFirst(".feat-image .caption, figure figcaption");
        Element image = article.selectFirst(".feat-image img[src], figure img[src]");
        if (image == null || caption == null || caption.text().isBlank()) return null;
        String credit = caption.text();
        String normalized = credit.toLowerCase(Locale.ROOT);
        if (normalized.matches(".*(?:by-nc|by-nd|by-sa|noncommercial|no derivatives|all rights reserved).*")) return null;
        boolean licensed = caption.select("a[href]").stream().anyMatch(link -> LICENSE.equals(link.absUrl("href")))
                || normalized.matches(".*\\bcc[ -]+by[ -]+4\\.0\\b.*");
        if (!licensed) return null;
        try {
            URI url = URI.create(image.absUrl("src"));
            if (!"https".equals(url.getScheme()) || url.getUserInfo() != null || url.getPort() != -1
                    || !("360info.org".equals(url.getHost()) || "www.360info.org".equals(url.getHost()))) return null;
            return new Image(url.toString(), credit, LICENSE);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static NewsFailure upstream() {
        return new NewsFailure(HttpStatus.BAD_GATEWAY, "NEWS_SOURCE_FETCH_FAILED", "원문 서버에서 기사 HTML을 가져오지 못했습니다.");
    }

    private static NewsFailure extraction() {
        return new NewsFailure(HttpStatus.UNPROCESSABLE_ENTITY, "NEWS_ARTICLE_NOT_USABLE", "기사 제목·본문·발행일을 확인할 수 없습니다.");
    }
}
