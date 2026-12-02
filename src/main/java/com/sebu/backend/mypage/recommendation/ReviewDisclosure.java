package com.sebu.backend.mypage.recommendation;

import java.util.Arrays;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Release complete narratives only when every word belongs to the public review vocabulary.
 * Unknown text stays local. Dropping whole narratives also preserves negation and context.
 */
final class ReviewDisclosure {
    private ReviewDisclosure() {}

    private static final Pattern CONTACT = Pattern.compile(
            "(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}|(?<!\\d)01[016789][ -]?\\d{3,4}[ -]?\\d{4}(?!\\d)");
    private static final String REDACTED = "[비공개]";

    private static final Set<String> WORDS = Arrays.stream("""
            연구 연구실 연구실에서 연구실은 팀 팀에서 팀원 팀원이 팀원과 팀원들이 팀원들과 팀원에게
            연락처는 연락처 이메일은 메일은 전화번호는 입니다 이었습니다
            교수님 교수님이 교수님께 교수님과 선배 선배가 선배와 선배에게 동료 동료가 동료와
            저는 나는 제가 내가 처음엔 처음에는 처음 첫 다음 이번 매주 매일 주에는 주에 주 동안 동안에는
            혼자 함께 직접 자주 가끔 항상 거의 전혀 다시 한 두 세 번 번만 때 에는
            발표 발표를 발표했다 발표했습니다 발표 자료 자료에 자료를 논문 논문을 읽고 읽었다 읽었습니다
            장비를 세팅했다 실험 실험을 실험에 참여했다 참여했습니다 참여한 프로젝트에 참여할 수 있었다 있었습니다
            의견을 피드백을 받았다 받았습니다 받지 않았다 않았습니다 못했다 못했습니다 없었다 없었습니다
            도왔다 도와줬다 도와주셨습니다 했다 했습니다 좋았다 좋았습니다 어려웠다 어려웠습니다
            분위기가 협력적이었다 협력적이었습니다 협력적이라는 보통이었다 경쟁적이었다 자유로웠다
            인건비는 인건비를 소액으로 충분히 지급됐다 지급되지 돈을
            학업과 연구를 병행할 연구에 집중할 기회가 기회를 있었고 없었고 하지만 반면
            내 내가 맡은 일은 역할은 제가 담당한 과제 과제를 수행했다 수행했습니다 정리했다
            주제 주제를 정했다 골랐다 세미나 미팅 회의 회의에서 주간 매일 매주 매달 정기적으로
            중간고사 기말고사 시험 시험기간 시험기간에 전 후 조교와 지도교수와 실험실에서
            월요일에 화요일에 수요일에 목요일에 금요일에 주말에 시간 시간을 시간에 일정을 조정했다 바꿨다
            그 밖의 주는 원래 출석했다 출근했다 퇴근했다 야근했다 쉬었다 휴식 시간이 부족했다
            저자로 공동저자로 있다는 약속은 약속을 표의 단위를 확인하는 것이었다
            연습 연습을 때는 문장을 같이 다듬어 주었다 듣지 못해서 수정했다 수정했습니다
            시약 목록을 목록 정리를 학회 학회에는 포스터를 설명했다 설명했습니다
            노트를 옮겨 적었고 가지 냉장고 온도를 기록하는 데이터 데이터를 분석했다 분석했습니다
            달 교통비를 조금 지급 여부는 보상을 받는지 듣지 못했다
            코드 표에 익명의 메모 줄이 남아 있어 오탈자를 고쳤다 누가 썼는지는 모른다
            멘토링을 교육을 안내를 받았고 질문을 하면 답변을 들었다 들었습니다 도움이 됐다 됐습니다
            """.strip().split("\\s+")).collect(Collectors.toUnmodifiableSet());

    static String shareableText(String text) {
        if (text == null || text.isBlank()) return "";
        String sanitized = CONTACT.matcher(text.strip()).replaceAll(REDACTED);
        for (String word : sanitized.split("[\\s.!?。]+")) {
            if (!REDACTED.equals(word) && !WORDS.contains(word)) return "";
        }
        return sanitized;
    }
}
