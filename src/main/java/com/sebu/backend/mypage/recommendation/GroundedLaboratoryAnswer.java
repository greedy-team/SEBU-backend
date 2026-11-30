package com.sebu.backend.mypage.recommendation;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.sebu.backend.mypage.recommendation.ClaudeLaboratoryRecommendationClient.CandidateInput;
import static com.sebu.backend.mypage.recommendation.ClaudeLaboratoryRecommendationClient.ReviewInput;
import static com.sebu.backend.mypage.recommendation.LaboratoryRecommendationModels.Evidence;
import static com.sebu.backend.mypage.recommendation.LaboratoryRecommendationModels.ModelAnswer;

/** Only publish evidence drawn from the selected laboratory. Keep provider-only excerpts out of the user response. */
record GroundedLaboratoryAnswer(Long laboratoryId, List<String> reviewSummary,
                                List<SentenceSources> summaryEvidence, String recommendationReason) {
    record SentenceSources(int sentenceIndex, List<Support> supports) {}
    record Support(long reviewId, String field, String value) {
        boolean matches(ReviewInput review) {
            if (review == null || field == null || value == null || value.isBlank()) return false;
            return switch (field) {
                case "content" -> value.strip().length() >= 2 && review.content().contains(value);
                case "contentSentence" -> review.sentences().containsKey(value);
                case "researchIntensity" -> value.equals(review.researchIntensity());
                case "compensation" -> value.equals(review.compensation());
                case "atmosphere" -> value.equals(review.atmosphere());
                case "tags" -> review.tags().contains(value);
                default -> false;
            };
        }
    }

    ModelAnswer verified(List<CandidateInput> candidates) {
        if (summaryEvidence == null) throw LaboratoryRecommendationFailure.invalid();
        if (laboratoryId == null) {
            if (!summaryEvidence.isEmpty()) throw LaboratoryRecommendationFailure.invalid();
            return new ModelAnswer(null, reviewSummary, List.of(), recommendationReason);
        }
        var candidate = candidates.stream().filter(lab -> lab.laboratoryId() == laboratoryId).findFirst()
                .orElseThrow(LaboratoryRecommendationFailure::invalid);
        Map<Long, ReviewInput> reviews = candidate.reviews().stream()
                .collect(Collectors.toMap(ReviewInput::id, review -> review));
        List<Evidence> evidence = summaryEvidence.stream().map(sentence -> {
            if (sentence == null || sentence.supports() == null || sentence.supports().isEmpty()
                    || sentence.supports().stream().anyMatch(s -> s == null || !s.matches(reviews.get(s.reviewId())))) {
                throw LaboratoryRecommendationFailure.invalid();
            }
            return new Evidence(sentence.sentenceIndex(), sentence.supports().stream()
                    .map(Support::reviewId).distinct().toList());
        }).toList();
        return new ModelAnswer(laboratoryId, reviewSummary, evidence, recommendationReason);
    }
}
