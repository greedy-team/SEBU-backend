package com.sebu.backend.news;

import com.sebu.backend.news.NewsModels.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Service
@Profile("ai-local")
@ConditionalOnProperty(name = "app.news.enabled", havingValue = "true")
class NewsService {
    private final NewsRepository repository;
    private final NewsSource crawler;
    private final ClaudeNewsClient claude;
    private final NewsSettings settings;

    NewsService(NewsRepository repository, NewsSource crawler, ClaudeNewsClient claude, NewsSettings settings) {
        this.repository = repository;
        this.crawler = crawler;
        this.claude = claude;
        this.settings = settings;
    }

    record Imported(long id, String originalUrl, boolean existing) {}

    Imported importArticle(String input) {
        return importArticle(input, null);
    }

    Imported importArticle(String input, Instant catalogPublishedAt) {
        long started = System.nanoTime();
        var requested = NewsSource.validate(input);
        String normalized = NewsSource.canonicalUrl(requested);
        boolean preview = NewsSource.PREVIEW_URL.equals(normalized);
        if (preview && !settings.previewEnabled()) throw NewsFailure.invalidUrl();
        var previous = repository.completedId(normalized);
        if (previous.isPresent()) return new Imported(previous.get(), normalized, true);
        Source source;
        try {
            source = preview ? NewsPreview.source() : crawler.fetch(requested);
        } catch (NewsFailure failure) {
            repository.recordExtractionFailure(normalized, failure);
            throw failure;
        }
        var claim = repository.claim(source);
        if (claim.existing()) return new Imported(claim.id(), source.originalUrl(), true);
        String stage = "CLAUDE";
        try {
            var candidates = repository.candidates();
            var paragraphs = NewsSource.paragraphsOf(source.body());
            Result result = preview ? NewsPreview.analyze(candidates)
                    : claude.analyze(source.title(), paragraphs, candidates);
            stage = "VALIDATION";
            result = validatedResult(result, candidates, paragraphs.size(), preview);
            stage = "ILLUSTRATION";
            var image = preview ? null : claude.illustrate(source.title(), result.analysis().keywords());
            if (image != null) result = withIllustrationUsage(result, image);
            stage = "STORAGE";
            Instant publishedAt = catalogPublishedAt != null && normalized.equals(source.originalUrl())
                    ? catalogPublishedAt : source.publishedAt();
            repository.complete(claim, source, result, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                    publishedAt, image == null ? null : image.svg());
            return new Imported(claim.id(), source.originalUrl(), false);
        } catch (NewsFailure failure) {
            repository.fail(claim, stage, failure.code);
            throw failure;
        } catch (RuntimeException failure) {
            repository.fail(claim, stage, "INTERNAL_SERVER_ERROR");
            throw failure;
        }
    }

    Detail reanalyze(long articleId) {
        long started = System.nanoTime();
        var article = repository.reanalysisText(articleId).orElseThrow(NewsService::missingArticle);
        var claim = repository.claimReanalysis(articleId);
        try {
            var candidates = repository.candidates();
            var paragraphs = NewsSource.paragraphsOf(article.body());
            var raw = claude.analyze(article.title(), paragraphs, candidates);
            var result = validatedResult(raw, candidates, paragraphs.size(), false);
            var image = claude.illustrate(article.title(), result.analysis().keywords());
            repository.completeReanalysis(claim, withIllustrationUsage(result, image),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), image.svg());
        } catch (RuntimeException failure) {
            releaseClaim(claim, failure);
            throw failure;
        }
        return detail(articleId);
    }

    private Result withIllustrationUsage(Result result, ClaudeNewsClient.Illustration image) {
        return new Result(result.analysis(), result.model(), result.elapsedMs() + image.elapsedMs(),
                result.inputTokens() + image.inputTokens(), result.outputTokens() + image.outputTokens());
    }

    private Result validatedResult(Result result, List<Candidate> candidates, int paragraphCount, boolean preview) {
        var analysis = validate(result.analysis(), candidates, paragraphCount, preview);
        return new Result(analysis, result.model(), result.elapsedMs(), result.inputTokens(), result.outputTokens());
    }

    private Analysis validate(Analysis value, List<Candidate> candidates, int paragraphCount, boolean preview) {
        if (value == null || value.summary() == null || value.summary().size() != 3
                || value.keywords() == null || value.keywords().size() > 32
                || value.fieldMatches() == null || value.fieldMatches().size() > 3) throw NewsFailure.invalidAnalysis();
        var summary = value.summary().stream().map(text -> bounded(text, 500)).toList();
        if (summary.stream().anyMatch(text -> !text.matches("(?s).*[가-힣].*") || text.lines().count() != 1)) {
            throw NewsFailure.invalidAnalysis("한국어 요약을 한 줄씩 반환해야 합니다.");
        }
        for (var sentence : summary) {
            var iterator = java.text.BreakIterator.getSentenceInstance(Locale.KOREAN);
            iterator.setText(sentence);
            iterator.first();
            if (iterator.next() != sentence.length()) {
                throw NewsFailure.invalidAnalysis("요약 배열의 각 항목은 한 문장이어야 합니다.");
            }
        }
        var keywords = new LinkedHashMap<String, String>();
        for (var raw : value.keywords()) {
            String keyword = bounded(raw, 100);
            keywords.putIfAbsent(keyword.toLowerCase(Locale.ROOT), keyword);
        }
        if (keywords.isEmpty() || keywords.size() > 8) throw NewsFailure.invalidAnalysis();
        var namesById = candidates.stream().collect(Collectors.toMap(Candidate::id, Candidate::name));
        var matched = new HashSet<Long>();
        var fields = new ArrayList<FieldMatch>();
        for (var match : value.fieldMatches()) {
            if (match == null || !namesById.containsKey(match.id())
                    || !namesById.get(match.id()).equals(match.fieldName())
                    || (!preview && (match.evidenceParagraph() < 1 || match.evidenceParagraph() > paragraphCount))
                    || !matched.add(match.id())) {
                continue;
            }
            fields.add(new FieldMatch(match.id(), match.fieldName(), bounded(match.reason(), 350),
                    match.evidenceParagraph()));
        }
        return new Analysis(summary, List.copyOf(keywords.values()), fields);
    }

    private String bounded(String value, int maxLength) {
        if (value == null || value.isBlank() || value.strip().length() > maxLength) throw NewsFailure.invalidAnalysis();
        return value.strip();
    }

    record Page(List<Card> items, long totalElements, int page, int size, boolean hasNext) {}

    Page list(String category, Long excludeArticleId, String keyword, int page, int size) {
        var articles = repository.ready(category, excludeArticleId, keyword, page, size);
        var fields = repository.fields(articles.stream().map(Card::id).toList()).stream()
                .collect(Collectors.groupingBy(NewsRepository.ArticleField::articleId,
                        Collectors.mapping(NewsRepository.ArticleField::field, Collectors.toList())));
        var items = articles.stream().map(article -> new Card(article.id(), article.title(), article.publishedDate(),
                article.sourceName(), article.image(), article.excerpt(),
                fields.getOrDefault(article.id(), List.of()), article.categoryCodes())).toList();
        long total = repository.countReady(category, excludeArticleId, keyword);
        return new Page(items, total, page, size, ((long) page + 1) * size < total);
    }

    Detail detail(long id) {
        return repository.detail(id).orElseThrow(NewsService::missingArticle);
    }

    Optional<String> illustration(long id) {
        return repository.illustration(id);
    }

    void generateIllustration(long id, boolean regenerate) {
        if (!regenerate && repository.illustration(id).isPresent()) return;
        NewsRepository.Claim claim;
        try {
            claim = regenerate ? repository.claimReanalysis(id) : repository.claimIllustration(id);
        } catch (NewsFailure failure) {
            if (repository.illustrationTopic(id).isEmpty()) throw missingArticle();
            throw failure;
        }
        try {
            var topic = repository.illustrationTopic(id).orElseThrow(NewsService::missingArticle);
            var image = claude.illustrate(topic.title(), topic.keywords(),
                    usage -> repository.recordIllustrationUsage(claim, usage));
            repository.completeIllustration(claim, image.svg());
        } catch (RuntimeException failure) {
            releaseClaim(claim, failure);
            throw failure;
        }
    }

    private void releaseClaim(NewsRepository.Claim claim, RuntimeException failure) {
        try {
            repository.releaseReanalysis(claim);
        } catch (RuntimeException releaseFailure) {
            failure.addSuppressed(releaseFailure);
        }
    }

    private static NewsFailure missingArticle() {
        return new NewsFailure(HttpStatus.NOT_FOUND, "NEWS_ARTICLE_NOT_FOUND", "해당 기사를 찾을 수 없습니다.");
    }
}
