package com.sebu.backend.news;

import com.sebu.backend.news.NewsModels.*;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

final class NewsPreview {
    private NewsPreview() {}

    static Source source() {
        return new Source(NewsSource.PREVIEW_URL, "로봇은 도시의 보행 공간에 어떻게 적응할까?",
                "로컬 화면 검증용 예시 문서입니다.", LocalDate.of(2026, 11, 21),
                null, "SEBU 로컬 예시", List.of(), null, null, true);
    }

    static Result analyze(List<Candidate> candidates) {
        var matches = candidates.stream().filter(candidate -> {
            String name = candidate.name().toLowerCase(Locale.ROOT);
            return name.contains("로봇") || name.contains("robot");
        }).limit(1).map(candidate -> new FieldMatch(candidate.id(), candidate.name(),
                "예시 문서가 보행 공간에서의 로봇 이동을 다룹니다.", 0)).toList();
        return new Result(new Analysis(List.of(
                "도시에서 이동하는 로봇은 보행자의 움직임을 알아차려야 합니다.",
                "좁고 혼잡한 공간에서는 안전하게 길을 찾는 기능이 중요합니다.",
                "로봇이 사람이 사용하는 공간에 적응하도록 설계하는 접근을 소개합니다."
        ), List.of("로봇", "보행 공간", "이동 계획"), matches), "local-preview", 0, 0, 0);
    }
}
