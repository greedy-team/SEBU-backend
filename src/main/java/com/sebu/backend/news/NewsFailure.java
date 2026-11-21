package com.sebu.backend.news;

import org.springframework.http.HttpStatus;

final class NewsFailure extends RuntimeException {
    final HttpStatus status;
    final String code;

    NewsFailure(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static NewsFailure invalidUrl() {
        return new NewsFailure(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "360info의 HTTPS 기사 주소를 입력해 주세요.");
    }

    static NewsFailure invalidAnalysis() {
        return invalidAnalysis("기사 요약 결과를 확인할 수 없습니다.");
    }

    static NewsFailure invalidAnalysis(String message) {
        return new NewsFailure(HttpStatus.BAD_GATEWAY, "NEWS_LLM_INVALID_OUTPUT", message);
    }
}
