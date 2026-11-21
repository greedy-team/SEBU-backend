package com.sebu.backend.news;

import com.sebu.backend.news.NewsModels.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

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
        long started = System.nanoTime();
        var requested = NewsSource.validate(input);
        String normalized = "https://360info.org" + requested.getPath().replaceFirst("/?$", "/");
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
            Result result = preview ? NewsPreview.analyze(candidates) : claude.analyze(source, candidates);
            stage = "VALIDATION";
            result = new Result(validate(result.analysis(), candidates), result.model(), result.elapsedMs(),
                    result.inputTokens(), result.outputTokens());
            stage = "STORAGE";
            repository.complete(claim, source, result, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            return new Imported(claim.id(), source.originalUrl(), false);
        } catch (NewsFailure failure) {
            repository.fail(claim, stage, failure.code);
            throw failure;
        } catch (RuntimeException failure) {
            repository.fail(claim, stage, "INTERNAL_SERVER_ERROR");
            throw failure;
        }
    }

    private Analysis validate(Analysis value, List<Candidate> candidates) {
        if (value == null || value.summary() == null || value.summary().size() != 3
                || value.keywords() == null || value.keywords().size() > 32
                || value.fieldMatches() == null || value.fieldMatches().size() > 3) throw NewsFailure.invalidAnalysis();
        var summary = value.summary().stream().map(text -> bounded(text, 500)).toList();
        if (summary.stream().anyMatch(text -> !text.matches("(?s).*[가-힣].*") || text.lines().count() != 1)) {
            throw NewsFailure.invalidAnalysis();
        }
        for (var sentence : summary) {
            var iterator = java.text.BreakIterator.getSentenceInstance(Locale.KOREAN);
            iterator.setText(sentence);
            iterator.first();
            if (iterator.next() != sentence.length()) throw NewsFailure.invalidAnalysis();
        }
        var keywords = new LinkedHashMap<String, String>();
        for (var raw : value.keywords()) {
            String keyword = bounded(raw, 100);
            keywords.putIfAbsent(keyword.toLowerCase(Locale.ROOT), keyword);
        }
        if (keywords.isEmpty() || keywords.size() > 8) throw NewsFailure.invalidAnalysis();
        var ids = candidates.stream().map(Candidate::id).collect(Collectors.toSet());
        var matched = new HashSet<Long>();
        var fields = new ArrayList<FieldMatch>();
        for (var match : value.fieldMatches()) {
            if (match == null || match.id() <= 0 || !ids.contains(match.id()) || !matched.add(match.id())) {
                throw NewsFailure.invalidAnalysis();
            }
            fields.add(new FieldMatch(match.id(), bounded(match.reason(), 600)));
        }
        return new Analysis(summary, List.copyOf(keywords.values()), fields);
    }

    private String bounded(String value, int maxLength) {
        if (value == null || value.isBlank() || value.strip().length() > maxLength) throw NewsFailure.invalidAnalysis();
        return value.strip();
    }

    record Page(List<Card> items, long totalElements, int page, int size, boolean hasNext) {}

    Page list(String category, Long excludeArticleId, int page, int size) {
        var articles = repository.ready(category, excludeArticleId, page, size);
        var fields = repository.fields(articles.stream().map(Card::id).toList()).stream()
                .collect(Collectors.groupingBy(NewsRepository.ArticleField::articleId,
                        Collectors.mapping(NewsRepository.ArticleField::field, Collectors.toList())));
        var items = articles.stream().map(article -> new Card(article.id(), article.title(), article.publishedDate(),
                article.sourceName(), article.image(), article.excerpt(),
                fields.getOrDefault(article.id(), List.of()), article.categoryCodes())).toList();
        long total = repository.countReady(category, excludeArticleId);
        return new Page(items, total, page, size, ((long) page + 1) * size < total);
    }

    Detail detail(long id) {
        var saved = repository.detail(id).orElseThrow(() -> new NewsFailure(HttpStatus.NOT_FOUND,
                "NEWS_ARTICLE_NOT_FOUND", "해당 기사를 찾을 수 없습니다."));
        var fields = repository.fields(List.of(id)).stream().map(NewsRepository.ArticleField::field).toList();
        return new Detail(id, saved.title(), saved.originalTitle(), saved.publishedDate(), saved.sourceName(),
                saved.originalUrl(), saved.authors(), saved.licenseUrl(), saved.image(), saved.summary(),
                saved.keywords(), saved.excerpt(), fields, repository.relatedLabs(id), saved.categoryCodes());
    }
}
