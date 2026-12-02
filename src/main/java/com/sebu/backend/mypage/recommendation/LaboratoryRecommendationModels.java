package com.sebu.backend.mypage.recommendation;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.stream.Collectors;
import com.sebu.backend.laboratoryreview.domain.Compensation;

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
                              List<Evidence> summaryEvidence, String recommendationReason) {
        ModelAnswer withObservedCompensation(List<ReviewSnapshot> snapshots) {
            var counts = new EnumMap<Compensation, Integer>(Compensation.class);
            for (ReviewSnapshot snapshot : snapshots) counts.merge(snapshot.review().compensation(), 1, Integer::sum);
            if (counts.size() <= 1) return this;
            String distribution = counts.entrySet().stream().map(entry -> {
                String label = switch (entry.getKey()) {
                    case NONE -> "없음";
                    case SMALL_AMOUNT -> "소액";
                    case SUFFICIENT -> "충분";
                };
                return "‘" + label + "’ " + entry.getValue() + "건";
            }).collect(Collectors.joining(", "));
            var summary = new ArrayList<>(reviewSummary);
            int last = summary.size() - 1;
            summary.set(last, "분석한 후기 " + snapshots.size() + "건에서 인건비 평가는 " + distribution + "으로 나뉘었습니다.");
            var ids = snapshots.stream().map(s -> s.review().id()).sorted().toList();
            var evidence = summaryEvidence.stream().map(e -> e.sentenceIndex() == last ? new Evidence(last, ids) : e).toList();
            return new ModelAnswer(laboratoryId, List.copyOf(summary), evidence, recommendationReason);
        }
    }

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

    record ReviewRevision(long id, LocalDateTime updatedAt, String digest) {
        static ReviewRevision of(ReviewSnapshot snapshot) {
            var review = snapshot.review();
            String text = String.join("|", review.researchIntensity().name(), review.compensation().name(),
                    review.atmosphere().name(), review.tags().stream().map(Enum::name).sorted().collect(Collectors.joining(",")),
                    snapshot.content() == null ? "" : snapshot.content());
            java.security.MessageDigest sha256;
            try {
                sha256 = java.security.MessageDigest.getInstance("SHA-256");
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
            return new ReviewRevision(snapshot.review().id(), snapshot.updatedAt(),
                    java.util.HexFormat.of().formatHex(sha256.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        }
    }

    record CandidateRevision(long laboratoryId, int totalReviewCount, List<ReviewRevision> sources) {}

    record Stored(Recommendation recommendation, List<CandidateRevision> candidates, String promptVersion) {}

    public record MyPageSelection(LaboratoryPreferenceModels.Preference preference, Recommendation recommendation) {}
}
