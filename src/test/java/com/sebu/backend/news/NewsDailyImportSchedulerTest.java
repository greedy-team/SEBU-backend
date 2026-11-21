package com.sebu.backend.news;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.support.CronExpression;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NewsDailyImportSchedulerTest {
    private static final LocalDate YESTERDAY_IN_SEOUL = LocalDate.of(2026, 11, 20);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T15:03:00Z"), ZoneOffset.UTC);
    private final NewsArticleCatalog catalog = mock(NewsArticleCatalog.class);
    private final NewsService news = mock(NewsService.class);
    private final NewsDailyImportScheduler scheduler = new NewsDailyImportScheduler(catalog, news, CLOCK);

    @Test
    void continuesAfterAnExistingArticleAndASingleFailure() {
        String existing = "https://360info.org/existing/";
        String failing = "https://360info.org/failing/";
        String newArticle = "https://360info.org/new-article/";
        when(catalog.latestOn(YESTERDAY_IN_SEOUL)).thenReturn(List.of(existing, failing, newArticle));
        when(news.importArticle(existing)).thenReturn(new NewsService.Imported(4, existing, true));
        when(news.importArticle(failing)).thenThrow(new NewsFailure(HttpStatus.BAD_GATEWAY, "NEWS_SOURCE_FETCH_FAILED",
                "Article fetch failed."));
        when(news.importArticle(newArticle)).thenReturn(new NewsService.Imported(5, newArticle, false));

        scheduler.importYesterday();

        var order = inOrder(catalog, news);
        order.verify(catalog).latestOn(YESTERDAY_IN_SEOUL);
        order.verify(news).importArticle(existing);
        order.verify(news).importArticle(failing);
        order.verify(news).importArticle(newArticle);
        order.verifyNoMoreInteractions();
    }

    @Test
    void skipsClaudePathWhenNoArticlesWerePublishedYesterday() {
        when(catalog.latestOn(YESTERDAY_IN_SEOUL)).thenReturn(List.of());

        scheduler.importYesterday();

        verifyNoInteractions(news);
    }

    @Test
    void skipsTheImportPathWhenTheCatalogFails() {
        when(catalog.latestOn(YESTERDAY_IN_SEOUL)).thenThrow(new NewsFailure(HttpStatus.BAD_GATEWAY,
                "NEWS_CATALOG_UNAVAILABLE", "Catalog failed."));

        scheduler.importYesterday();

        verifyNoInteractions(news);
    }

    @Test
    void runsAtNineInSeoulOnConsecutiveDays() throws NoSuchMethodException {
        var annotation = NewsDailyImportScheduler.class.getMethod("importYesterday").getAnnotation(Scheduled.class);
        assertThat(annotation.zone()).isEqualTo("Asia/Seoul");
        var cron = CronExpression.parse(annotation.cron());
        var zone = ZoneId.of(annotation.zone());
        var before = ZonedDateTime.of(2026, 11, 21, 8, 59, 59, 0, zone);

        var first = cron.next(before);
        assertThat(first).isEqualTo(ZonedDateTime.of(2026, 11, 21, 9, 0, 0, 0, zone));
        assertThat(cron.next(first)).isEqualTo(first.plusDays(1));
    }

    @Test
    void registersTheCronOnlyWhenLocalProfileAndBothFlagsAreActive() {
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(Scheduling.class, NewsArticleCatalog.class, NewsDailyImportScheduler.class)
                .withBean(Clock.class, () -> CLOCK);

        runner.withPropertyValues("app.news.enabled=true", "app.news.daily-import-enabled=true")
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
                .run(context -> assertThat(context).doesNotHaveBean(NewsDailyImportScheduler.class));
        var local = runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("ai-local"));
        local.withPropertyValues("app.news.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(NewsDailyImportScheduler.class));
        local.withPropertyValues("app.news.daily-import-enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(NewsDailyImportScheduler.class));
        local.withPropertyValues("app.news.enabled=true", "app.news.daily-import-enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(NewsDailyImportScheduler.class);
                    assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks())
                            .hasSize(1);
                });
    }

    @EnableScheduling
    static class Scheduling {
        @Bean
        NewsService newsService() {
            return mock(NewsService.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }
}
