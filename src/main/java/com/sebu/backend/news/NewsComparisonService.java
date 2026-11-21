package com.sebu.backend.news;

import com.sebu.backend.news.NewsModels.Candidate;
import com.sebu.backend.news.NewsModels.RelatedField;
import com.sebu.backend.news.NewsModels.RelatedLab;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

@Service
@Profile("ai-local")
@ConditionalOnProperty(name = "app.news.enabled", havingValue = "true")
class NewsComparisonService {
    private final NewsRepository repository;
    private final NewsService news;
    private final NewsEmbeddingClient embeddings;

    NewsComparisonService(NewsRepository repository, NewsService news, NewsEmbeddingClient embeddings) {
        this.repository = repository;
        this.news = news;
        this.embeddings = embeddings;
    }

    record StoredSelection(List<RelatedField> researchFields, List<RelatedLab> recommendedLaboratories) {}
    record ScoredField(long id, String name, double score) {}
    record EmbeddingSelection(String model, String revision, double minimumScore, int candidateCount,
                              String catalogSha256, Long catalogBuildMs, long searchMs, int articleChunks,
                              List<ScoredField> researchFields, List<RelatedLab> recommendedLaboratories) {}
    record Comparison(long id, String title, String originalUrl, List<String> summary,
                      StoredSelection claude, EmbeddingSelection embedding) {}

    Comparison compare(long articleId) {
        var source = repository.reanalysisText(articleId)
                .orElseThrow(() -> new NewsFailure(HttpStatus.NOT_FOUND, "NEWS_ARTICLE_NOT_FOUND",
                        "비교할 저장 기사를 찾을 수 없습니다."));
        var stored = news.detail(articleId);
        var candidates = repository.candidates();
        var ranking = embeddings.rank(source.title(), source.body(), candidates);
        var fields = validatedFields(ranking, candidates);
        var labs = repository.relatedLabsForFields(fields.stream().map(ScoredField::id).toList());
        var embedding = new EmbeddingSelection(ranking.model(), ranking.revision(), ranking.minimumScore(),
                ranking.candidateCount(), ranking.catalogSha256(), ranking.catalogBuildMs(), ranking.searchMs(),
                ranking.articleChunks(), fields, labs);
        return new Comparison(articleId, stored.title(), stored.originalUrl(), stored.summary(),
                new StoredSelection(stored.researchFields(), stored.recommendedLaboratories()), embedding);
    }

    private List<ScoredField> validatedFields(NewsEmbeddingClient.Ranking ranking, List<Candidate> candidates) {
        if (ranking == null || ranking.matches() == null || ranking.matches().size() > 3
                || ranking.candidateCount() != candidates.size() || ranking.model() == null
                || ranking.revision() == null || ranking.catalogSha256() == null
                || !ranking.catalogSha256().matches("[a-f0-9]{64}")
                || !Double.isFinite(ranking.minimumScore()) || ranking.minimumScore() < 0
                || ranking.minimumScore() > 1 || ranking.articleChunks() < 1 || ranking.searchMs() < 0
                || (ranking.catalogBuildMs() != null && ranking.catalogBuildMs() < 0)) {
            throw NewsEmbeddingClient.invalidResponse();
        }
        var names = candidates.stream().collect(Collectors.toMap(Candidate::id, Candidate::name));
        var seen = new HashSet<Long>();
        var fields = new ArrayList<ScoredField>();
        double previous = 1;
        for (var match : ranking.matches()) {
            if (match == null || !names.containsKey(match.id()) || !seen.add(match.id())
                    || !Double.isFinite(match.score()) || match.score() < ranking.minimumScore() - 0.0000005
                    || match.score() > previous) {
                throw NewsEmbeddingClient.invalidResponse();
            }
            fields.add(new ScoredField(match.id(), names.get(match.id()), match.score()));
            previous = match.score();
        }
        return List.copyOf(fields);
    }
}
