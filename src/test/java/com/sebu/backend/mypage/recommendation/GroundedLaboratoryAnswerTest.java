package com.sebu.backend.mypage.recommendation;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.sebu.backend.mypage.recommendation.GroundedLaboratoryAnswer.*;
import static com.sebu.backend.mypage.recommendation.ClaudeLaboratoryRecommendationClient.*;

class GroundedLaboratoryAnswerTest {
    private final List<CandidateInput> labs = List.of(
            new CandidateInput(10, List.of(new ReviewInput(1, "LOW", "NONE", "NORMAL", List.of(), "장비를 세팅했다."))),
            new CandidateInput(20, List.of(new ReviewInput(2, "HIGH", "SMALL_AMOUNT", "NORMAL",
                    List.of("ACTIVE_FEEDBACK"), "발표 자료에 의견을 받았다."))));

    private GroundedLaboratoryAnswer result(Support... supports) {
        return new GroundedLaboratoryAnswer(20L, List.of("자료에 의견을 받았다."),
                List.of(new SentenceSources(0, List.of(supports))), "소액 보상이 일치한다.");
    }

    @Test
    void verifiesQuotedTextAndTypedRatingsAgainstTheSameChosenReview() {
        var answer = result(new Support(2, "content", "의견을 받았다"), new Support(2, "compensation", "SMALL_AMOUNT"))
                .verified(labs);
        assertThat(answer.summaryEvidence().getFirst().reviewIds()).containsExactly(2L);
    }

    @Test
    void resolvesOnlyExistingSentenceKeysFromTheCitedReview() {
        var input = new ReviewInput(2, "HIGH", "NONE", "NORMAL", List.of(), "처음엔 혼자 발표했다. 다음 주에는 동료가 도왔다.");
        assertThat(input.sentences()).containsEntry("2", "다음 주에는 동료가 도왔다.");
        assertThat(new Support(2, "contentSentence", "2").matches(input)).isTrue();
        assertThat(new Support(2, "contentSentence", "3").matches(input)).isFalse();
    }

    @Test
    void rejectsEvidenceFromAnotherLaboratoryEvenWithARealIdOrARealExcerpt() {
        for (var support : List.of(new Support(1, "content", "장비를 세팅했다"),
                new Support(2, "content", "장비를 세팅했다"), new Support(2, "compensation", "SUFFICIENT"))) {
            assertThatThrownBy(() -> result(support).verified(labs)).isInstanceOf(LaboratoryRecommendationFailure.class);
        }
    }
}
