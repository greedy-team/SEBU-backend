package com.sebu.backend.news;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.laboratory.repository.LaboratoryResearchFieldRepository;
import com.sebu.backend.news.NewsModels.Analysis;
import com.sebu.backend.news.NewsModels.Card;
import com.sebu.backend.news.NewsModels.Result;
import com.sebu.backend.news.NewsModels.Source;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@Testcontainers(disabledWithoutDocker = true)
class NewsPersistenceMySqlTest {
    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("sebu_news_test");
    private static final String[] LOCATIONS = {"classpath:db/migration", "classpath:db/ai-local"};
    private static final LocalDate DAY = LocalDate.of(2026, 11, 20);

    private static DriverManagerDataSource dataSource;
    private static JdbcClient jdbc;

    @BeforeAll
    static void migrateBlankDatabaseAndUpgradeLegacyNews() {
        dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(dataSource).locations(LOCATIONS).target("57").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        insertLegacy("legacy-first");
        insertLegacy("legacy-second");
        Flyway.configure().dataSource(dataSource).locations(LOCATIONS).load().migrate();
    }

    @Test
    void sortsByPublicationTimeEvenWhenOlderArticleHasHigherId() {
        var repository = repository();
        long newer = publish(repository, "newer", "2026-11-20T07:00:00Z");
        long older = publish(repository, "older", "2026-11-20T03:00:00Z");

        assertThat(older).isGreaterThan(newer);
        assertThat(repository.ready(null, null, 0, 20)).extracting(Card::title)
                .containsSubsequence("newer", "older", "legacy-second", "legacy-first");
        assertThat(jdbc.sql("SELECT published_at_utc FROM news_article WHERE id = ?").param(newer)
                .query(LocalDateTime.class).single()).isEqualTo(LocalDateTime.of(2026, 11, 20, 7, 0));
        assertThat(jdbc.sql("SELECT published_at_utc IS NULL FROM news_article WHERE original_title = 'legacy-first'")
                .query(Boolean.class).single()).isTrue();
    }

    private static NewsRepository repository() {
        return new NewsRepository(jdbc, new ObjectMapper(), new NewsSettings("", "", Duration.ofSeconds(45), false),
                mock(LaboratoryResearchFieldRepository.class));
    }

    private static void insertLegacy(String title) {
        jdbc.sql("""
                INSERT INTO news_article (original_url, original_title, published_date, status, summary_json)
                VALUES (?, ?, ?, 'READY', '["기존 요약입니다."]')
                """).params("https://360info.org/" + title + "/", title, DAY).update();
    }

    private long publish(NewsRepository repository, String title, String publishedAt) {
        var instant = Instant.parse(publishedAt);
        var source = new Source("https://360info.org/" + title + "/", title, "Test article body.", DAY, instant,
                "360info", List.of(), null, null, false);
        var claim = repository.claim(source);
        var result = new Result(new Analysis(List.of("요약입니다."), List.of("테스트"), List.of()), "test", 0, 0, 0);
        repository.complete(claim, source, result, 0, instant);
        return claim.id();
    }
}
