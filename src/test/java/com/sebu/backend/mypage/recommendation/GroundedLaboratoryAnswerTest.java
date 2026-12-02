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

    @Test
    void privateNarrativesNeverAppearInSerializedCandidatesOrNumberedSentences() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String privateText : List.of("김민수와 발표했다.", "010-0000-1234", "mail@example.invalid",
                "@private_handle", "202612345", "개인 식별 메모")) {
            var review = new ReviewInput(1, "LOW", "NONE", "NORMAL", List.of(), "혼자 발표했다. " + privateText);
            assertThat(json.writeValueAsString(review)).doesNotContain(privateText);
            assertThat(review.sentences().values()).noneMatch(sentence -> sentence.contains(privateText));
            assertThat(review.compensation()).isEqualTo("NONE");
        }
    }

    @Test
    void contactIsMaskedInBothTextAndNumberedEvidenceWithoutDroppingIndependentExperience() {
        var review = new ReviewInput(1, "LOW", "NONE", "NORMAL", List.of(),
                "연락처는 010-0000-1234. 혼자 발표했다.");
        assertThat(review.content()).isEqualTo("연락처는 [비공개]. 혼자 발표했다.");
        assertThat(review.sentences()).containsEntry("2", "혼자 발표했다.");
    }

    @Test
    void keepsUncertaintyAndNegativeExperiencesIntact() {
        for (String text : List.of("첫 달 교통비를 조금 받았다. 다음 달 지급 여부는 듣지 못했다.",
                "논문 저자로 참여할 수 있다는 약속은 받지 않았다. 내가 맡은 일은 표의 단위를 확인하는 것이었다.",
                "코드 표에 익명의 메모 한 줄이 남아 있어 오탈자를 고쳤다. 누가 썼는지는 모른다.")) {
            assertThat(ReviewDisclosure.shareableText(text)).isEqualTo(text);
        }
    }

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
