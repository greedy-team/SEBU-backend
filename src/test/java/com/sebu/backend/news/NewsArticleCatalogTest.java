package com.sebu.backend.news;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.news.NewsArticleCatalog.ArticleLink;
import com.sebu.backend.news.NewsArticleCatalog.CatalogPage;
import com.sebu.backend.news.NewsArticleCatalog.Post;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class NewsArticleCatalogTest {
    private static final LocalDate DAY = LocalDate.of(2026, 11, 20);
    private static final String AFTER = "2026-11-19T23:59:59+09:00";
    private static final String BEFORE = "2026-11-21T00:00:00+09:00";
    private final NewsArticleCatalog catalog = spy(new NewsArticleCatalog(new ObjectMapper()));

    @Test
    void choosesThreeNewestDistinctArticlesInTheSeoulDay() {
        doReturn(new CatalogPage(List.of(
                post("at-start", "2026-11-19T15:00:00"),
                post("prior-day", "2026-11-19T14:59:59"),
                post("next-day", "2026-11-20T15:00:00"),
                post("by-noon", "2026-11-20T03:00:00"),
                new Post("https://www.360info.org/by-noon/?utm_source=test", "2026-11-20T03:00:00"),
                post("last-second", "2026-11-20T14:59:59"),
                post("by-evening", "2026-11-20T09:00:00"),
                new Post("https://example.org/not-a-source/", "2026-11-20T14:59:59"),
                post("sebu-local-preview", "2026-11-20T14:59:58"),
                post("missing-date", null)
        ), 1)).when(catalog).fetchPage(AFTER, BEFORE, 1);

        assertThat(catalog.latestOn(DAY)).extracting(ArticleLink::url).containsExactly(
                "https://360info.org/last-second/", "https://360info.org/by-evening/", "https://360info.org/by-noon/");
    }

    @Test
    void includesSeoulMidnightAndFetchesAnotherPageAfterDuplicates() {
        doReturn(new CatalogPage(List.of(
                post("new", "2026-11-20T03:00:00"),
                new Post("https://www.360info.org/new", "2026-11-20T03:00:00"),
                post("older-day", "2026-11-19T14:59:59")
        ), 2)).when(catalog).fetchPage(AFTER, BEFORE, 1);
        doReturn(new CatalogPage(List.of(
                post("start", "2026-11-19T15:00:00"),
                post("invalid", "invalid")
        ), 2)).when(catalog).fetchPage(AFTER, BEFORE, 2);

        assertThat(catalog.latestOn(DAY)).containsExactly(
                new ArticleLink("https://360info.org/new/", Instant.parse("2026-11-20T03:00:00Z")),
                new ArticleLink("https://360info.org/start/", Instant.parse("2026-11-19T15:00:00Z")));
    }

    @Test
    void returnsNoArticlesForEmptyCatalog() {
        doReturn(new CatalogPage(List.of(), 0)).when(catalog).fetchPage(AFTER, BEFORE, 1);

        assertThat(catalog.latestOn(DAY)).isEmpty();
    }

    @Test
    void retriesTheSamePageAfterATemporaryFailure() {
        doThrow(failure(HttpStatus.SERVICE_UNAVAILABLE))
                .doReturn(new CatalogPage(List.of(post("retry", "2026-11-20T03:00:00")), 1))
                .when(catalog).fetchPage(AFTER, BEFORE, 1);

        assertThat(catalog.latestOn(DAY)).containsExactly(
                new ArticleLink("https://360info.org/retry/", Instant.parse("2026-11-20T03:00:00Z")));
        verify(catalog, times(2)).fetchPage(AFTER, BEFORE, 1);
    }

    @Test
    void stopsAfterThreeAttemptsOnPersistentTemporaryFailure() {
        var failure = failure(HttpStatus.SERVICE_UNAVAILABLE);
        doThrow(failure).when(catalog).fetchPage(AFTER, BEFORE, 1);

        assertThatThrownBy(() -> catalog.latestOn(DAY)).isSameAs(failure);
        verify(catalog, times(3)).fetchPage(AFTER, BEFORE, 1);
    }

    @Test
    void doesNotRetryAnInvalidCatalogResponse() {
        var failure = failure(HttpStatus.BAD_GATEWAY);
        doThrow(failure).when(catalog).fetchPage(AFTER, BEFORE, 1);

        assertThatThrownBy(() -> catalog.latestOn(DAY)).isSameAs(failure);
        verify(catalog).fetchPage(AFTER, BEFORE, 1);
    }

    private static NewsFailure failure(HttpStatus status) {
        return new NewsFailure(status, "NEWS_CATALOG_UNAVAILABLE", "Catalog unavailable.");
    }

    private static Post post(String slug, String date) {
        return new Post("https://360info.org/" + slug + "/", date);
    }
}
