package com.sebu.backend.mypage.recommendation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.laboratoryreview.domain.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static com.sebu.backend.mypage.recommendation.ClaudeLaboratoryRecommendationClient.*;
import static com.sebu.backend.mypage.recommendation.LaboratoryRecommendationModels.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in, paid model comparison on synthetic inputs only. Writes no database rows. */
@EnabledIfEnvironmentVariable(named = "SEBU_SUMMARY_EVAL_DIR", matches = ".+")
class ReviewSummaryComparisonTest {
    private static final LocalDateTime DATE = LocalDateTime.of(2026, 11, 30, 0, 0);
    private record Scenario(String name, List<ReviewInput> reviews) {}

    private static ReviewInput review(long id, String text) {
        return new ReviewInput(id, "MEDIUM", "SMALL_AMOUNT", "NORMAL", List.of(), text);
    }

    @Test
    void collectFreshSummariesWithProductionClientAndCompensationAggregation() throws Exception {
        var cases = List.of(
                new Scenario("01-exception", List.of(review(101, "중간고사 전 화요일에 한 번만 조교와 실험 시간을 바꿨다. 그 밖의 주는 원래 시간에 출석했다."))),
                new Scenario("02-negative", List.of(review(201, "논문 저자로 참여할 수 있다는 약속은 받지 않았다. 내가 맡은 일은 표의 단위를 확인하는 것이었다."))),
                new Scenario("03-conflict", List.of(review(301, "발표 연습 때 동료가 문장을 같이 다듬어 주었다."),
                        review(302, "내 발표 연습 때는 의견을 듣지 못해서 혼자 수정했다."))),
                new Scenario("04-minority", List.of(review(401, "시약 목록을 정리했다. 나는 학회 포스터를 한 번 설명했다."),
                        review(402, "나는 실험 노트를 옮겨 적었고 학회에는 가지 않았다."),
                        review(403, "내 역할은 냉장고 온도를 기록하는 것이었다."))),
                new Scenario("05-pay", List.of(review(501, "첫 달 교통비를 조금 받았다. 다음 달 지급 여부는 듣지 못했다."),
                        new ReviewInput(502, "MEDIUM", "NONE", "NORMAL", List.of(), "내가 참여한 두 주 동안에는 돈을 받지 않았다."))),
                new Scenario("06-unknown-actor", List.of(review(601, "코드 표에 익명의 메모 한 줄이 남아 있어 오탈자를 고쳤다. 누가 썼는지는 모른다."))));
        var json = new ObjectMapper();
        var client = new ClaudeLaboratoryRecommendationClient(json, System.getenv("ANTHROPIC_API_KEY"),
                System.getenv("ANTHROPIC_MODEL"), Duration.ofSeconds(70));
        var preference = new LaboratoryPreferenceModels.Selection(ResearchIntensity.MEDIUM,
                Compensation.SMALL_AMOUNT, Atmosphere.NORMAL, List.of());
        Path dir = Files.createDirectories(Path.of(System.getenv("SEBU_SUMMARY_EVAL_DIR")));
        var failures = new ArrayList<String>();
        for (var scenario : cases) {
            var lab = new CandidateInput(88, scenario.reviews());
            var result = json.createObjectNode();
            result.set("input", json.valueToTree(Map.of("preference", preference, "candidate", lab)));
            try {
                var answer = client.select(preference, List.of(lab));
                if (answer.laboratoryId() != null) {
                    var snapshots = lab.reviews().stream().map(r -> new ReviewSnapshot(
                            new LaboratoryCandidateSelector.Review(r.id(), lab.laboratoryId(), DATE,
                                    ResearchIntensity.valueOf(r.researchIntensity()), Compensation.valueOf(r.compensation()),
                                    Atmosphere.valueOf(r.atmosphere()), Set.of()), DATE, r.content())).toList();
                    answer = answer.withObservedCompensation(snapshots);
                }
                result.set("answer", json.valueToTree(answer));
            } catch (LaboratoryRecommendationFailure ex) {
                failures.add(scenario.name());
                result.put("error", ex.getMessage());
            }
            json.writerWithDefaultPrettyPrinter().writeValue(dir.resolve(scenario.name() + ".json").toFile(), result);
        }
        assertThat(failures).isEmpty();
    }
}
