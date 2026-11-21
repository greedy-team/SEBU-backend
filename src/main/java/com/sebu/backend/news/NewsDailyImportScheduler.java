package com.sebu.backend.news;

import com.sebu.backend.global.logging.BatchLog;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@Component
@Profile("ai-local")
@ConditionalOnProperty(prefix = "app.news", name = {"enabled", "daily-import-enabled"}, havingValue = "true")
class NewsDailyImportScheduler {
    private final NewsArticleCatalog catalog;
    private final NewsService news;
    private final Clock clock;

    NewsDailyImportScheduler(NewsArticleCatalog catalog, NewsService news, Clock clock) {
        this.catalog = catalog;
        this.news = news;
        this.clock = clock;
    }

    @Scheduled(cron = "0 0 9 * * *", zone = NewsArticleCatalog.SEOUL)
    public void importYesterday() {
        var log = BatchLog.start("NEWS_DAILY_IMPORT");
        LocalDate day = LocalDate.ofInstant(clock.instant(), ZoneId.of(NewsArticleCatalog.SEOUL)).minusDays(1);
        List<NewsArticleCatalog.ArticleLink> articles;
        try {
            articles = catalog.latestOn(day);
        } catch (RuntimeException failure) {
            log.failed(failure);
            return;
        }

        RuntimeException firstFailure = null;
        int failures = 0;
        for (var article : articles) {
            try {
                if (!news.importArticle(article.url(), article.publishedAt()).existing()) log.processed(1);
            } catch (RuntimeException failure) {
                if (firstFailure == null) firstFailure = failure;
                failures++;
            }
        }
        if (firstFailure == null) {
            log.complete(articles.size() == NewsArticleCatalog.MAX_ARTICLES);
        } else {
            log.failed(failures, firstFailure);
        }
    }
}
