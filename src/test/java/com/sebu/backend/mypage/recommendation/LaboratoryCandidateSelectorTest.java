package com.sebu.backend.mypage.recommendation;

import com.sebu.backend.laboratoryreview.domain.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import static com.sebu.backend.mypage.recommendation.LaboratoryPreferenceModels.*;
import static org.assertj.core.api.Assertions.*;

class LaboratoryCandidateSelectorTest {
    private final LocalDateTime time = LocalDateTime.of(2026, 11, 26, 12, 0);

    private Selection preference(List<LaboratoryReviewTag> tags) {
        return new Selection(ResearchIntensity.MEDIUM, Compensation.SMALL_AMOUNT, Atmosphere.COOPERATIVE, tags);
    }
    private LaboratoryCandidateSelector.Review review(long id, long lab, LocalDateTime created,
                                                      Set<LaboratoryReviewTag> tags) {
        return new LaboratoryCandidateSelector.Review(id, lab, created, ResearchIntensity.MEDIUM,
                Compensation.SMALL_AMOUNT, Atmosphere.COOPERATIVE, tags);
    }

    @Test
    void normalizesTagDuplicatesAndOrder() {
        assertThat(preference(List.of(LaboratoryReviewTag.ACTIVE_FEEDBACK,
                LaboratoryReviewTag.STRUCTURED_RESEARCH_GUIDANCE, LaboratoryReviewTag.ACTIVE_FEEDBACK)))
                .isEqualTo(preference(List.of(LaboratoryReviewTag.STRUCTURED_RESEARCH_GUIDANCE,
                        LaboratoryReviewTag.ACTIVE_FEEDBACK)));
    }

    @Test
    void matchesSpecification9375PercentAndEvidence() {
        var guidance = LaboratoryReviewTag.STRUCTURED_RESEARCH_GUIDANCE;
        var feedback = LaboratoryReviewTag.ACTIVE_FEEDBACK;
        var result = LaboratoryCandidateSelector.select(preference(List.of(guidance, feedback)), List.of(
                review(901, 123, time, Set.of(guidance)),
                review(902, 123, time.plusSeconds(1), Set.of(guidance, feedback))), 5, 5).getFirst();
        assertThat((double) result.scoreNumerator() / result.scoreDenominator()).isEqualTo(0.9375);
        assertThat(result.totalReviewCount()).isEqualTo(2);
        assertThat(result.matchedPreferences()).filteredOn(m -> m.value().equals("ACTIVE_FEEDBACK"))
                .singleElement().satisfies(m -> assertThat(m.reviewIds()).containsExactly(902L));
    }

    @Test
    void selectsNewestFiveButCountsAllAndOrdersNumericLabIds() {
        var reviews = new java.util.ArrayList<LaboratoryCandidateSelector.Review>();
        for (int i = 1; i <= 7; i++) reviews.add(review(i, 10, time, Set.of()));
        reviews.add(review(20, 2, time, Set.of()));
        var results = LaboratoryCandidateSelector.select(preference(List.of()), reviews, 5, 5);
        assertThat(results).extracting(LaboratoryCandidateSelector.Candidate::laboratoryId).containsExactly(2L, 10L);
        assertThat(results.get(1).totalReviewCount()).isEqualTo(7);
        assertThat(results.get(1).reviews()).extracting(LaboratoryCandidateSelector.Review::id)
                .containsExactly(7L, 6L, 5L, 4L, 3L);
    }

    @Test
    void zeroOverlapProducesNoCandidates() {
        var r = new LaboratoryCandidateSelector.Review(1, 1, time, ResearchIntensity.LOW,
                Compensation.NONE, Atmosphere.COMPETITIVE, Set.of());
        assertThat(LaboratoryCandidateSelector.select(preference(List.of()), List.of(r), 5, 5)).isEmpty();
        assertThat(LaboratoryCandidateSelector.select(preference(List.of()), List.of(), 5, 5)).isEmpty();
    }

    @Test
    void duplicateJoinRowsDoNotIncreaseCount() {
        var r = review(1, 1, time, Set.of());
        var result = LaboratoryCandidateSelector.select(preference(List.of()), List.of(r, r), 5, 5);
        assertThat(result.getFirst().totalReviewCount()).isEqualTo(1);
    }

    @Test
    void rejectsConflictingRowsAndInvalidLimits() {
        assertThatThrownBy(() -> LaboratoryCandidateSelector.select(preference(List.of()), List.of(
                review(1, 1, time, Set.of()), review(1, 2, time, Set.of())), 5, 5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LaboratoryCandidateSelector.select(preference(List.of()), List.of(), 6, 5))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
