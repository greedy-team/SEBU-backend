package com.sebu.backend.news;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.news.NewsModels.*;
import com.sebu.backend.laboratory.repository.LaboratoryResearchFieldRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Repository
@Profile("ai-local")
@ConditionalOnProperty(name = "app.news.enabled", havingValue = "true")
class NewsRepository {
    private static final String VISIBLE_ARTICLES = """
            FROM news_article a
            WHERE a.status = 'READY' AND (a.preview = FALSE OR :previewEnabled = TRUE)
                AND (:excluded IS NULL OR a.id <> :excluded)
                AND (:category IS NULL OR EXISTS (
                    SELECT 1 FROM news_article_category c WHERE c.article_id = a.id AND c.category_code = :category
                ))
                AND (:keyword IS NULL OR LOCATE(LOWER(:keyword), LOWER(a.original_title)) > 0 OR EXISTS (
                    SELECT 1 FROM JSON_TABLE(COALESCE(a.keywords_json, '[]'), '$[*]' COLUMNS (
                        keyword_text VARCHAR(100) PATH '$'
                    )) AS keywords
                    WHERE LOCATE(LOWER(:keyword), LOWER(keywords.keyword_text)) > 0
                ))
            """;
    private static final String RELATED_LABS = """
            WITH ranked_fields AS (%s)
            SELECT l.id, l.name, d.id AS department_id, d.name AS department, p.name AS professor
            FROM ranked_fields af
            JOIN laboratory_research_field lf ON lf.research_field_id = af.research_field_id
            JOIN laboratory l ON l.id = lf.laboratory_id AND l.deleted_at IS NULL
            JOIN department d ON d.id = l.department_id
            JOIN professor p ON p.id = l.professor_id
            GROUP BY l.id, l.name, d.id, d.name, p.name
            ORDER BY SUM(CASE af.position_no WHEN 1 THEN 4 WHEN 2 THEN 2 ELSE 1 END) DESC, l.id LIMIT 3
            """;

    record Claim(long id, String token, boolean existing) {}
    record ReanalysisText(String title, String body) {}
    record IllustrationTopic(String title, List<String> keywords) {}
    private record SavedDetail(Detail article, String body) {}

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final NewsSettings settings;
    private final LaboratoryResearchFieldRepository laboratoryFields;

    NewsRepository(JdbcClient jdbc, ObjectMapper json, NewsSettings settings,
                   LaboratoryResearchFieldRepository laboratoryFields) {
        this.jdbc = jdbc;
        this.json = json;
        this.settings = settings;
        this.laboratoryFields = laboratoryFields;
    }

    Optional<Long> completedId(String url) {
        return jdbc.sql("SELECT id FROM news_article WHERE original_url = ? AND status = 'READY'")
                .param(url).query(Long.class).optional();
    }

    Claim claim(Source source) {
        String token = UUID.randomUUID().toString();
        Instant now = Instant.now();
        try {
            jdbc.sql("""
                    INSERT INTO news_article (original_url, original_title, published_date, status, attempt_token, updated_at)
                    VALUES (?, ?, ?, 'PROCESSING', ?, ?)
                    """).params(source.originalUrl(), source.title(), source.publishedDate(), token, Timestamp.from(now)).update();
        } catch (DuplicateKeyException duplicate) {
            int updated = jdbc.sql("""
                    UPDATE news_article SET status = 'PROCESSING', attempt_token = ?, updated_at = ?,
                        failure_stage = NULL, error_code = NULL, original_title = ?, published_date = ?
                    WHERE original_url = ?
                        AND (status = 'FAILED' OR (status = 'PROCESSING' AND updated_at < ?))
                    """).params(token, Timestamp.from(now), source.title(), source.publishedDate(),
                    source.originalUrl(), Timestamp.from(now.minus(5, ChronoUnit.MINUTES))).update();
            if (updated == 0) {
                return completedId(source.originalUrl()).map(id -> new Claim(id, null, true))
                        .orElseThrow(() -> new NewsFailure(org.springframework.http.HttpStatus.CONFLICT,
                                "NEWS_IMPORT_IN_PROGRESS", "같은 기사를 처리 중입니다."));
            }
        }
        long id = jdbc.sql("SELECT id FROM news_article WHERE original_url = ? AND attempt_token = ?")
                .params(source.originalUrl(), token).query(Long.class).single();
        return new Claim(id, token, false);
    }

    void recordExtractionFailure(String url, NewsFailure failure) {
        try {
            jdbc.sql("""
                    INSERT INTO news_article (original_url, status, failure_stage, error_code, updated_at)
                    VALUES (?, 'FAILED', 'EXTRACTION', ?, ?)
                    """).params(url, failure.code, Timestamp.from(Instant.now())).update();
        } catch (DuplicateKeyException duplicate) {
            jdbc.sql("""
                    UPDATE news_article SET failure_stage = 'EXTRACTION', error_code = ?, updated_at = ?
                    WHERE original_url = ? AND status = 'FAILED'
                    """).params(failure.code, Timestamp.from(Instant.now()), url).update();
        }
    }

    void fail(Claim claim, String stage, String code) {
        jdbc.sql("""
                UPDATE news_article SET status = 'FAILED', attempt_token = NULL, updated_at = ?,
                    failure_stage = ?, error_code = ?
                WHERE id = ? AND attempt_token = ? AND status = 'PROCESSING'
                """).params(Timestamp.from(Instant.now()), stage, code, claim.id(), claim.token()).update();
    }

    List<Candidate> candidates() {
        // The local catalog currently contains verified IDs and names.
        return jdbc.sql("SELECT id, name FROM research_field ORDER BY id")
                .query((row, index) -> new Candidate(row.getLong("id"), row.getString("name"))).list();
    }

    @Transactional
    public void complete(Claim claim, Source source, Result result, long processingMs, Instant publishedAt,
                         String illustration) {
        var publishedAtUtc = publishedAt == null ? null : LocalDateTime.ofInstant(publishedAt, ZoneOffset.UTC);
        if (jdbc.sql("""
                UPDATE news_article SET status = 'READY', attempt_token = NULL, updated_at = ?,
                    published_at_utc = ?, source_name = ?, authors_json = ?, license_url = ?, illustration_svg = ?, body = ?,
                    summary_json = ?, keywords_json = ?, preview = ?, model_id = ?, claude_elapsed_ms = ?,
                    input_tokens = ?, output_tokens = ?, processing_ms = ?
                WHERE id = ? AND attempt_token = ? AND status = 'PROCESSING'
                """).param(Timestamp.from(Instant.now())).param(publishedAtUtc)
                .param(source.sourceName()).param(write(source.authors()))
                .param(source.licenseUrl()).param(illustration)
                .param(source.body()).param(write(result.analysis().summary())).param(write(result.analysis().keywords()))
                .param(source.preview()).param(result.model()).param(result.elapsedMs()).param(result.inputTokens())
                .param(result.outputTokens()).param(processingMs).param(claim.id()).param(claim.token()).update() != 1) {
            throw analysisConflict();
        }
        saveFieldLinks(claim.id(), result.analysis().fieldMatches());
    }

    Optional<ReanalysisText> reanalysisText(long id) {
        return jdbc.sql("""
                SELECT original_title, body FROM news_article
                WHERE id = ? AND status = 'READY' AND preview = FALSE AND CHAR_LENGTH(body) > 0
                """).param(id).query((row, index) ->
                new ReanalysisText(row.getString("original_title"), row.getString("body"))).optional();
    }

    Claim claimReanalysis(long id) {
        return claimReady(id, false);
    }

    Claim claimIllustration(long id) {
        return claimReady(id, true);
    }

    private Claim claimReady(long id, boolean needsIllustration) {
        String token = UUID.randomUUID().toString();
        Instant now = Instant.now();
        int updated = jdbc.sql("""
                UPDATE news_article SET attempt_token = ?, updated_at = ?
                WHERE id = ? AND status = 'READY' AND preview = FALSE
                    AND (attempt_token IS NULL OR updated_at < ?)
                    AND (? = FALSE OR illustration_svg IS NULL)
                """).params(token, Timestamp.from(now), id, Timestamp.from(now.minus(5, ChronoUnit.MINUTES)),
                needsIllustration).update();
        if (updated != 1) throw analysisConflict();
        return new Claim(id, token, false);
    }

    void releaseReanalysis(Claim claim) {
        jdbc.sql("UPDATE news_article SET attempt_token = NULL WHERE id = ? AND status = 'READY' AND attempt_token = ?")
                .params(claim.id(), claim.token()).update();
    }

    Optional<IllustrationTopic> illustrationTopic(long id) {
        return jdbc.sql("""
                SELECT original_title, COALESCE(keywords_json, '[]') AS keywords_json
                FROM news_article WHERE id = ? AND status = 'READY' AND preview = FALSE
                """).param(id).query((row, index) ->
                new IllustrationTopic(row.getString("original_title"), strings(row.getString("keywords_json")))).optional();
    }

    void recordIllustrationUsage(Claim claim, ClaudeNewsClient.Usage usage) {
        jdbc.sql("""
                INSERT INTO news_illustration_usage
                    (attempt_token, article_id, model_id, elapsed_ms, input_tokens, output_tokens)
                VALUES (?, ?, ?, ?, ?, ?)
                """).params(claim.token(), claim.id(), usage.model(), usage.elapsedMs(), usage.inputTokens(),
                usage.outputTokens()).update();
    }

    void completeIllustration(Claim claim, String svg) {
        int updated = jdbc.sql("""
                UPDATE news_article SET illustration_svg = ?, attempt_token = NULL, updated_at = ?
                WHERE id = ? AND status = 'READY' AND preview = FALSE AND attempt_token = ?
                """).params(svg, Timestamp.from(Instant.now()), claim.id(), claim.token()).update();
        if (updated != 1) throw analysisConflict();
    }

    Optional<String> illustration(long id) {
        return jdbc.sql("""
                SELECT illustration_svg FROM news_article WHERE id = ? AND status = 'READY'
                    AND (preview = FALSE OR ? = TRUE) AND illustration_svg IS NOT NULL
                """).params(id, settings.previewEnabled()).query(String.class).optional();
    }

    @Transactional
    public void completeReanalysis(Claim claim, Result result, long processingMs, String svg) {
        int updated = jdbc.sql("""
                UPDATE news_article SET attempt_token = NULL, updated_at = ?,
                    summary_json = ?, keywords_json = ?, model_id = ?, claude_elapsed_ms = ?,
                    input_tokens = ?, output_tokens = ?, processing_ms = ?, illustration_svg = ?
                WHERE id = ? AND status = 'READY' AND preview = FALSE AND attempt_token = ?
                """).params(Timestamp.from(Instant.now()), write(result.analysis().summary()),
                write(result.analysis().keywords()), result.model(), result.elapsedMs(), result.inputTokens(),
                result.outputTokens(), processingMs, svg, claim.id(), claim.token()).update();
        if (updated != 1) throw analysisConflict();
        jdbc.sql("DELETE FROM news_article_category WHERE article_id = ?").param(claim.id()).update();
        jdbc.sql("DELETE FROM news_article_research_field WHERE article_id = ?").param(claim.id()).update();
        saveFieldLinks(claim.id(), result.analysis().fieldMatches());
    }

    private NewsFailure analysisConflict() {
        return new NewsFailure(org.springframework.http.HttpStatus.CONFLICT, "NEWS_IMPORT_IN_PROGRESS",
                "기사를 처리 중이거나 처리권이 만료되었습니다.");
    }

    private void saveFieldLinks(long articleId, List<FieldMatch> fieldMatches) {
        int position = 0;
        for (var match : fieldMatches) {
            jdbc.sql("""
                    INSERT INTO news_article_research_field (article_id, research_field_id, position_no, reason)
                    VALUES (?, ?, ?, ?)
                    """).params(articleId, match.id(), ++position, NewsRecommendationEvidence.store(match)).update();
        }
        jdbc.sql("""
                INSERT INTO news_article_category (article_id, category_code)
                SELECT DISTINCT article_field.article_id, tab.category_code
                FROM news_article_research_field article_field
                JOIN news_research_field_tab_mapping tab
                    ON tab.research_field_id = article_field.research_field_id
                WHERE article_field.article_id = ?
                """).param(articleId).update();
    }

    List<Card> ready(String category, Long excludeArticleId, String keyword, int page, int size) {
        var cards = visible("""
                SELECT a.id, a.original_title, a.published_date, a.source_name, a.summary_json,
                       a.illustration_svg IS NOT NULL AS has_illustration
                """,
                " ORDER BY COALESCE(a.published_at_utc, CAST(a.published_date AS DATETIME)) DESC, a.id DESC"
                        + " LIMIT :size OFFSET :offset", category, excludeArticleId, keyword)
                .param("size", size).param("offset", (long) page * size).query((row, index) ->
                        new Card(row.getLong("id"), row.getString("original_title"),
                                row.getObject("published_date", LocalDate.class), row.getString("source_name"), image(row),
                                strings(row.getString("summary_json")).getFirst(), List.of(), List.of())).list();
        var categoryCodes = categories(cards.stream().map(Card::id).toList());
        return cards.stream().map(card -> new Card(card.id(), card.title(), card.publishedDate(), card.sourceName(),
                card.image(), card.excerpt(), List.of(), categoryCodes.getOrDefault(card.id(), List.of()))).toList();
    }

    long countReady(String category, Long excludeArticleId, String keyword) {
        return visible("SELECT COUNT(*) ", "", category, excludeArticleId, keyword).query(Long.class).single();
    }

    private JdbcClient.StatementSpec visible(String select, String suffix, String category, Long excludeArticleId,
                                             String keyword) {
        return jdbc.sql(select + VISIBLE_ARTICLES + suffix)
                .param("previewEnabled", settings.previewEnabled())
                .param("excluded", excludeArticleId, java.sql.Types.BIGINT)
                .param("category", category, java.sql.Types.VARCHAR)
                .param("keyword", keyword, java.sql.Types.VARCHAR);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<Detail> detail(long id) {
        return jdbc.sql("""
                SELECT id, original_title, published_date, source_name, original_url, authors_json, license_url, summary_json,
                       keywords_json, preview, body, illustration_svg IS NOT NULL AS has_illustration
                FROM news_article WHERE id = ? AND status = 'READY' AND (preview = FALSE OR ? = TRUE)
                """).params(id, settings.previewEnabled()).query(this::mapDetail).optional()
                .map(saved -> {
                    var article = saved.article();
                    var labs = relatedLabs(id);
                    return new Detail(article.id(), article.title(), article.originalTitle(), article.publishedDate(),
                            article.sourceName(), article.originalUrl(), article.authors(), article.licenseUrl(),
                            article.image(), article.summary(), article.keywords(), article.excerpt(),
                            fields(List.of(id)).stream().map(ArticleField::field).toList(), labs,
                            categories(List.of(id)).getOrDefault(id, List.of()),
                            recommendationEvidence(id, labs, NewsSource.paragraphsOf(saved.body())));
                });
    }

    private SavedDetail mapDetail(ResultSet row, int index) throws SQLException {
        long id = row.getLong("id");
        String title = row.getString("original_title");
        var summary = strings(row.getString("summary_json"));
        var article = new Detail(id, title, title, row.getObject("published_date", LocalDate.class),
                row.getString("source_name"), row.getString("original_url"), strings(row.getString("authors_json")),
                row.getString("license_url"), image(row), summary, strings(row.getString("keywords_json")),
                summary.getFirst(), List.of(), List.of(), List.of(), Map.of());
        boolean canQuote = !row.getBoolean("preview") && NewsSource.LICENSE.equals(article.licenseUrl());
        return new SavedDetail(article, canQuote ? row.getString("body") : null);
    }

    private Map<Long, List<RecommendationEvidence>> recommendationEvidence(long articleId, List<RelatedLab> labs,
                                                                           List<String> paragraphs) {
        if (labs.isEmpty()) return Map.of();
        var result = new LinkedHashMap<Long, List<RecommendationEvidence>>();
        jdbc.sql("""
                SELECT lf.laboratory_id, rf.id AS field_id, rf.name, af.reason
                FROM news_article_research_field af
                JOIN research_field rf ON rf.id = af.research_field_id
                JOIN laboratory_research_field lf ON lf.research_field_id = af.research_field_id
                WHERE af.article_id = :articleId AND lf.laboratory_id IN (:labIds)
                ORDER BY lf.laboratory_id, af.position_no
                """).param("articleId", articleId).param("labIds", labs.stream().map(RelatedLab::id).toList())
                .query(row -> {
                    var evidence = NewsRecommendationEvidence.read(row.getLong("field_id"), row.getString("name"),
                            row.getString("reason"), paragraphs);
                    result.computeIfAbsent(row.getLong("laboratory_id"), ignored -> new ArrayList<>()).add(evidence);
                });
        return result;
    }

    private Image image(ResultSet row) throws SQLException {
        return row.getBoolean("has_illustration")
                ? new Image("/api/v1/news/articles/" + row.getLong("id") + "/illustration.svg", "AI_SVG")
                : null;
    }

    private Map<Long, List<String>> categories(List<Long> articleIds) {
        if (articleIds.isEmpty()) return Map.of();
        var result = new HashMap<Long, List<String>>();
        jdbc.sql("""
                SELECT article_id, category_code FROM news_article_category
                WHERE article_id IN (:ids) ORDER BY category_code
                """).param("ids", articleIds).query(row -> {
            result.computeIfAbsent(row.getLong("article_id"), ignored -> new ArrayList<>())
                    .add(row.getString("category_code"));
        });
        return result;
    }

    record ArticleField(long articleId, RelatedField field) {}

    List<ArticleField> fields(Collection<Long> articleIds) {
        if (articleIds.isEmpty()) return List.of();
        return jdbc.sql("""
                SELECT af.article_id, rf.id, rf.name
                FROM news_article_research_field af
                JOIN research_field rf ON rf.id = af.research_field_id
                WHERE af.article_id IN (:ids) ORDER BY af.article_id, af.position_no
                """).param("ids", articleIds).query((r, i) ->
                new ArticleField(r.getLong("article_id"),
                        new RelatedField(r.getLong("id"), r.getString("name")))).list();
    }

    record LabRow(long id, String name, Department department, Professor professor) {}

    List<RelatedLab> relatedLabs(long articleId) {
        return relatedLabs(jdbc.sql(RELATED_LABS.formatted("""
                SELECT research_field_id, position_no
                FROM news_article_research_field WHERE article_id = :articleId
                """)).param("articleId", articleId));
    }

    List<RelatedLab> relatedLabsForFields(List<Long> orderedFieldIds) {
        if (orderedFieldIds.isEmpty()) return List.of();
        return relatedLabs(jdbc.sql(RELATED_LABS.formatted("""
                SELECT research_field_id, position_no
                FROM JSON_TABLE(:fieldIds, '$[*]' COLUMNS (
                    research_field_id BIGINT PATH '$', position_no FOR ORDINALITY
                )) fields
                """)).param("fieldIds", write(orderedFieldIds)));
    }

    private List<RelatedLab> relatedLabs(JdbcClient.StatementSpec query) {
        var rows = query.query((r, i) -> new LabRow(r.getLong("id"), r.getString("name"),
                new Department(r.getLong("department_id"), r.getString("department")),
                new Professor(r.getString("professor")))).list();
        if (rows.isEmpty()) return List.of();
        var fields = laboratoryFields.findFieldsByLaboratoryIds(rows.stream().map(LabRow::id).toList()).stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        com.sebu.backend.laboratory.repository.LaboratoryResearchFieldProjection::getLaboratoryId,
                        java.util.stream.Collectors.mapping(
                                com.sebu.backend.laboratory.repository.LaboratoryResearchFieldProjection::getName,
                                java.util.stream.Collectors.toList())));
        return rows.stream().map(row -> new RelatedLab(row.id(), row.name(), row.department(), row.professor(),
                fields.getOrDefault(row.id(), List.of()))).toList();
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize news data", exception);
        }
    }

    private List<String> strings(String value) {
        return read(value, new TypeReference<List<String>>() {});
    }

    private <T> T read(String value, TypeReference<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not read saved news data", exception);
        }
    }
}
