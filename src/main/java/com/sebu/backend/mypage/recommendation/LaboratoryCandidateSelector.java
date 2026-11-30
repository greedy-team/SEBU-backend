package com.sebu.backend.mypage.recommendation;

import com.sebu.backend.laboratoryreview.domain.*;
import java.time.LocalDateTime;
import java.util.*;
import static com.sebu.backend.mypage.recommendation.LaboratoryPreferenceModels.Selection;

/** Pure candidate calculation. Input must already satisfy the public-review query policy. */
public final class LaboratoryCandidateSelector {
    private LaboratoryCandidateSelector() {}

    public record Review(long id, long laboratoryId, LocalDateTime createdAt,
                         ResearchIntensity researchIntensity, Compensation compensation,
                         Atmosphere atmosphere, Set<LaboratoryReviewTag> tags) {
        public Review {
            if (id <= 0 || laboratoryId <= 0) throw new IllegalArgumentException("INVALID_ID");
            Objects.requireNonNull(createdAt);
            Objects.requireNonNull(researchIntensity);
            Objects.requireNonNull(compensation);
            Objects.requireNonNull(atmosphere);
            tags = Set.copyOf(tags);
        }
    }
    public record Match(String field, String value, List<Long> reviewIds) {
        public Match { reviewIds = List.copyOf(reviewIds); }
    }
    public record Candidate(long laboratoryId, int totalReviewCount, List<Review> reviews,
                            long scoreNumerator, long scoreDenominator, List<Match> matchedPreferences) {
        public Candidate {
            reviews = List.copyOf(reviews);
            matchedPreferences = List.copyOf(matchedPreferences);
        }
    }

    public static List<Candidate> select(Selection preference, List<Review> input,
                                         int reviewLimit, int candidateLimit) {
        if (reviewLimit < 1 || reviewLimit > 5 || candidateLimit < 1 || candidateLimit > 5) {
            throw new IllegalArgumentException("LIMIT_MUST_BE_BETWEEN_1_AND_5");
        }
        Map<Long, Review> unique = new HashMap<>();
        for (Review review : input) {
            Review previous = unique.putIfAbsent(review.id(), review);
            if (previous != null && !previous.equals(review)) {
                throw new IllegalArgumentException("CONFLICTING_REVIEW_ROWS");
            }
        }
        Map<Long, List<Review>> groups = new HashMap<>();
        unique.values().forEach(review -> groups.computeIfAbsent(review.laboratoryId(), id -> new ArrayList<>()).add(review));
        List<Candidate> candidates = new ArrayList<>();
        for (var entry : groups.entrySet()) {
            var reviews = entry.getValue().stream().sorted(Comparator.comparing(Review::createdAt)
                    .thenComparingLong(Review::id).reversed()).limit(reviewLimit).toList();
            List<Match> matches = new ArrayList<>();
            add(matches, "researchIntensity", preference.researchIntensity().name(), reviews.stream()
                    .filter(r -> r.researchIntensity() == preference.researchIntensity()).map(Review::id).toList());
            add(matches, "compensation", preference.compensation().name(), reviews.stream()
                    .filter(r -> r.compensation() == preference.compensation()).map(Review::id).toList());
            add(matches, "atmosphere", preference.atmosphere().name(), reviews.stream()
                    .filter(r -> r.atmosphere() == preference.atmosphere()).map(Review::id).toList());
            long evaluationHits = matches.stream().mapToLong(m -> m.reviewIds().size()).sum();
            long tagHits = 0;
            for (var tag : preference.tags()) {
                var ids = reviews.stream().filter(r -> r.tags().contains(tag)).map(Review::id).toList();
                tagHits += ids.size();
                add(matches, "tags", tag.name(), ids);
            }
            long k = preference.tags().size();
            long numerator = k == 0 ? evaluationHits : evaluationHits * k + tagHits;
            long denominator = k == 0 ? 3L * reviews.size() : 4L * reviews.size() * k;
            if (numerator > 0) candidates.add(new Candidate(entry.getKey(), entry.getValue().size(),
                    reviews, numerator, denominator, matches));
        }
        // Both limits <=5 and at most ten tags: cross-products are safely within long range.
        candidates.sort((a, b) -> {
            int score = Long.compare(b.scoreNumerator() * a.scoreDenominator(),
                    a.scoreNumerator() * b.scoreDenominator());
            return score != 0 ? score : Long.compare(a.laboratoryId(), b.laboratoryId());
        });
        return candidates.stream().limit(candidateLimit).toList();
    }

    private static void add(List<Match> matches, String field, String value, List<Long> ids) {
        if (!ids.isEmpty()) matches.add(new Match(field, value, ids.stream().distinct().sorted().toList()));
    }
}
