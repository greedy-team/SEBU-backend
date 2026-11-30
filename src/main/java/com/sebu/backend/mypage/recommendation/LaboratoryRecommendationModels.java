package com.sebu.backend.mypage.recommendation;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;

public final class LaboratoryRecommendationModels {
    private LaboratoryRecommendationModels() {}

    public record GenerateRequest(@NotNull JsonNode preferenceVersion) {
        long version() {
            if (!preferenceVersion.isIntegralNumber() || !preferenceVersion.canConvertToLong()
                    || preferenceVersion.longValue() < 1) {
                throw LaboratoryRecommendationFailure.invalidInput();
            }
            return preferenceVersion.longValue();
        }
    }

    public enum Status { READY, NO_MATCH }

    public record NamedEntity(String id, String name) {}

    public record Laboratory(String id, String name, NamedEntity professor, NamedEntity department) {}

    public record Evidence(int sentenceIndex, List<Long> reviewIds) {}

    public record ReviewSnapshot(LaboratoryCandidateSelector.Review review, LocalDateTime updatedAt, String content) {}

    public record ModelAnswer(Long laboratoryId, List<String> reviewSummary,
                              List<Evidence> summaryEvidence, String recommendationReason) {}

    public record Recommendation(Status status, long preferenceVersion, OffsetDateTime generatedAt,
                                 Laboratory laboratory, List<String> reviewSummary, List<Evidence> summaryEvidence,
                                 String recommendationReason,
                                 List<LaboratoryCandidateSelector.Match> matchedPreferences,
                                 int totalReviewCount, int analyzedReviewCount) {
        static Recommendation noMatch(long version, OffsetDateTime now) {
            return new Recommendation(Status.NO_MATCH, version, now, null, List.of(), List.of(),
                    "현재 후기로는 선택한 조건에 맞는 연구실을 추천하기 어렵습니다.",
                    List.of(), 0, 0);
        }

        Recommendation withLaboratory(Laboratory current, int reviewCount) {
            return new Recommendation(status, preferenceVersion, generatedAt, current, reviewSummary, summaryEvidence,
                    recommendationReason, matchedPreferences, reviewCount, analyzedReviewCount);
        }
    }

    record Stored(Recommendation recommendation, List<ReviewSnapshot> reviews) {}

    public record MyPageSelection(LaboratoryPreferenceModels.Preference preference, Recommendation recommendation) {}
}
