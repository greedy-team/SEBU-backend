package com.sebu.backend.news;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.laboratory.repository.LaboratoryResearchFieldRepository;
import com.sebu.backend.news.NewsModels.Analysis;
import com.sebu.backend.news.NewsModels.Card;
import com.sebu.backend.news.NewsModels.FieldMatch;
import com.sebu.backend.news.NewsModels.RecommendationEvidence;
import com.sebu.backend.news.NewsModels.Result;
import com.sebu.backend.news.NewsModels.RelatedField;
import com.sebu.backend.news.NewsModels.Source;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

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
        jdbc.sql("""
                UPDATE news_article SET image_json = '{"url":"https://360info.org/old-photo.png"}'
                WHERE original_title = 'legacy-first'
                """).update();
        Flyway.configure().dataSource(dataSource).locations(LOCATIONS).load().migrate();
    }

    @Test
    void sortsByPublicationTimeEvenWhenOlderArticleHasHigherId() {
        var repository = repository();
        long newer = publish(repository, "newer", "2026-11-20T07:00:00Z");
        long older = publish(repository, "older", "2026-11-20T03:00:00Z");

        assertThat(older).isGreaterThan(newer);
        assertThat(repository.ready(null, null, null, 0, 20)).extracting(Card::title)
                .containsSubsequence("newer", "older", "legacy-second", "legacy-first");
        assertThat(jdbc.sql("SELECT published_at_utc FROM news_article WHERE id = ?").param(newer)
                .query(LocalDateTime.class).single()).isEqualTo(LocalDateTime.of(2026, 11, 20, 7, 0));
        assertThat(jdbc.sql("SELECT published_at_utc IS NULL FROM news_article WHERE original_title = 'legacy-first'")
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void searchesTitlesAndSavedKeywordsBeforePaginatingWithinCategory() {
        var repository = repository();
        long titleMatch = publish(repository, "SearchProbe TITLE", "2026-11-20T08:00:00Z");
        long keywordMatch = publish(repository, "keyword-only", "2026-11-20T07:00:00Z");
        long anotherCategory = publish(repository, "SearchProbe elsewhere", "2026-11-20T06:00:00Z");
        jdbc.sql("UPDATE news_article SET keywords_json = JSON_ARRAY('SearchProbe', '정밀도 95%_') WHERE id = ?")
                .param(keywordMatch).update();
        jdbc.sql("INSERT INTO news_article_category VALUES (?, 'ROBOTICS'), (?, 'ROBOTICS'), (?, 'AI_DATA')")
                .params(titleMatch, keywordMatch, anotherCategory).update();

        assertThat(repository.ready("ROBOTICS", null, "searchprobe", 0, 1)).extracting(Card::id)
                .containsExactly(titleMatch);
        assertThat(repository.ready("ROBOTICS", null, "searchprobe", 1, 1)).extracting(Card::id)
                .containsExactly(keywordMatch);
        assertThat(repository.countReady("ROBOTICS", null, "searchprobe")).isEqualTo(2);
        assertThat(repository.ready(null, null, "%_", 0, 20)).extracting(Card::id).containsExactly(keywordMatch);
        assertThat(repository.countReady(null, keywordMatch, "정밀도")).isZero();
    }

    @Test
    void preservesArticlesWhileStoringAndServingOnlyGeneratedIllustrations() {
        var repository = repository();
        var legacy = repository.ready(null, null, "legacy-first", 0, 20).getFirst();
        assertThat(legacy.image()).isNull();
        assertThat(repository.illustration(legacy.id())).isEmpty();

        var shapes = new ObjectMapper().createArrayNode();
        shapes.addObject().put("kind", "roundRect").put("color", "blue").put("x", 140).put("y", 70)
                .put("w", 120).put("h", 60);
        var rendererResult = NewsIllustration.render(shapes);
        assertThat(rendererResult).startsWith("<svg");
        long existingId = publish(repository, "illustration-backfill", "2026-11-20T08:00:00Z");
        var before = repository.detail(existingId).orElseThrow();
        var attempt = repository.claimIllustration(existingId);
        repository.recordIllustrationUsage(attempt, new ClaudeNewsClient.Usage("model-a", 100, 41, 13));
        repository.completeIllustration(attempt, rendererResult);
        var failedAttempt = repository.claimReanalysis(existingId);
        repository.recordIllustrationUsage(failedAttempt, new ClaudeNewsClient.Usage("model-b", 200, 23, 11));
        repository.releaseReanalysis(failedAttempt);
        assertThat(jdbc.sql("SELECT input_tokens FROM news_illustration_usage WHERE article_id=? ORDER BY model_id")
                .param(existingId).query(Long.class).list()).containsExactly(41L, 23L);
        assertThat(jdbc.sql("SELECT SUM(output_tokens) FROM news_illustration_usage WHERE article_id=?")
                .param(existingId).query(Long.class).single()).isEqualTo(24L);
        assertThat(jdbc.sql("SELECT SUM(elapsed_ms) FROM news_illustration_usage WHERE article_id=?")
                .param(existingId).query(Long.class).single()).isEqualTo(300L);
        var after = repository.detail(existingId).orElseThrow();
        assertThat(after.summary()).isEqualTo(before.summary());
        assertThat(after.researchFields()).isEqualTo(before.researchFields());
        assertThat(after.image()).isEqualTo(new NewsModels.Image(
                "/api/v1/news/articles/" + existingId + "/illustration.svg", "AI_SVG"));
        assertThat(repository.illustration(existingId)).contains(rendererResult);
    }

    @Test
    void attachesEvidenceOnlyToTheLabsWithTheMatchedField() {
        var repository = repository();
        var labIds = jdbc.sql("SELECT id FROM laboratory WHERE deleted_at IS NULL ORDER BY id LIMIT 2")
                .query(Long.class).list();
        long firstLab = labIds.get(0);
        long secondLab = labIds.get(1);
        long backedField = insertField("evidence-backed");
        long legacyField = insertField("evidence-legacy");
        long invalidField = insertField("evidence-invalid");
        jdbc.sql("INSERT INTO laboratory_research_field (laboratory_id, research_field_id) VALUES (?, ?), (?, ?), (?, ?)")
                .params(firstLab, backedField, firstLab, legacyField, secondLab, invalidField).update();

        var source = new Source("https://360info.org/evidence-test/", "Evidence Test",
                "Opening paragraph.\n\n  Matching passage from the article.  ",
                DAY, null, "360info", List.of(), NewsSource.LICENSE, false);
        var claim = repository.claim(source);
        var fields = List.of(new FieldMatch(backedField, "evidence-backed", "분야 추천 근거", 2),
                new FieldMatch(invalidField, "evidence-invalid", "저장된 문단이 범위를 벗어남", 30),
                new FieldMatch(legacyField, "evidence-legacy", "이전 분석의 추천 이유", 0));
        var result = new Result(new Analysis(List.of("요약입니다."), List.of("테스트"), fields), "test", 0, 0, 0);
        repository.complete(claim, source, result, 0, null, null);

        var evidence = repository.detail(claim.id()).orElseThrow().recommendationEvidence();
        assertThat(evidence).containsOnlyKeys(firstLab, secondLab);
        assertThat(evidence.get(firstLab)).containsExactly(
                new RecommendationEvidence(backedField, "evidence-backed", "분야 추천 근거", 2,
                        "Matching passage from the article."),
                new RecommendationEvidence(legacyField, "evidence-legacy", "이전 분석의 추천 이유", null, null));
        assertThat(evidence.get(secondLab)).containsExactly(
                new RecommendationEvidence(invalidField, "evidence-invalid", "저장된 문단이 범위를 벗어남", null, null));

        jdbc.sql("UPDATE news_article SET license_url = NULL WHERE id = ?").param(claim.id()).update();
        var withoutLicense = repository.detail(claim.id()).orElseThrow().recommendationEvidence();
        assertThat(withoutLicense.get(firstLab)).containsExactly(
                new RecommendationEvidence(backedField, "evidence-backed", "분야 추천 근거", null, null),
                new RecommendationEvidence(legacyField, "evidence-legacy", "이전 분석의 추천 이유", null, null));
    }

    @Test
    void detailUsesTheSameSnapshotWhenAnalysisChangesDuringItsRead() {
        var target = spy(repository());
        long articleId = publish(target, "snapshot-test", "2026-11-20T05:00:00Z");
        long beforeField = insertField("snapshot-before");
        long afterField = insertField("snapshot-after");
        jdbc.sql("""
                INSERT INTO news_article_research_field (article_id, research_field_id, position_no, reason)
                VALUES (?, ?, 1, 'reason')
                """).params(articleId, beforeField).update();
        jdbc.sql("INSERT INTO news_article_category VALUES (?, 'ROBOTICS')").param(articleId).update();

        var transactions = new JdbcTransactionManager(dataSource);
        var updated = new AtomicBoolean();
        doAnswer(invocation -> {
            if (updated.compareAndSet(false, true)) {
                CompletableFuture.runAsync(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    jdbc.sql("UPDATE news_article SET summary_json = '[\"새 요약입니다.\"]' WHERE id = ?")
                            .param(articleId).update();
                    jdbc.sql("UPDATE news_article_research_field SET research_field_id = ? WHERE article_id = ?")
                            .params(afterField, articleId).update();
                    jdbc.sql("UPDATE news_article_category SET category_code = 'AI_DATA' WHERE article_id = ?")
                            .param(articleId).update();
                })).get(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).when(target).fields(List.of(articleId));

        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(transactions);
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource(false));
        proxy.addAdvice(advice);
        var repository = (NewsRepository) proxy.getProxy();

        var before = repository.detail(articleId).orElseThrow();
        assertThat(before.summary()).containsExactly("요약입니다.");
        assertThat(before.researchFields()).extracting(RelatedField::id).containsExactly(beforeField);
        assertThat(before.categoryCodes()).containsExactly("ROBOTICS");

        var after = repository.detail(articleId).orElseThrow();
        assertThat(after.summary()).containsExactly("새 요약입니다.");
        assertThat(after.researchFields()).extracting(RelatedField::id).containsExactly(afterField);
        assertThat(after.categoryCodes()).containsExactly("AI_DATA");
    }

    private static long insertField(String name) {
        jdbc.sql("INSERT INTO research_field (name) VALUES (?)").param(name).update();
        return jdbc.sql("SELECT id FROM research_field WHERE name = ?").param(name).query(Long.class).single();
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
                "360info", List.of(), null, false);
        var claim = repository.claim(source);
        var result = new Result(new Analysis(List.of("요약입니다."), List.of("테스트"), List.of()), "test", 0, 0, 0);
        repository.complete(claim, source, result, 0, instant, null);
        return claim.id();
    }
}
