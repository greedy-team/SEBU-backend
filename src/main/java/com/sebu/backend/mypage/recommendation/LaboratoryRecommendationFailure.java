package com.sebu.backend.mypage.recommendation;

import org.springframework.http.HttpStatus;

final class LaboratoryRecommendationFailure extends RuntimeException {
    final HttpStatus status;
    final String code;
    final Integer retryAfter;

    LaboratoryRecommendationFailure(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    LaboratoryRecommendationFailure(HttpStatus status, String code, String message, Integer retryAfter) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfter = retryAfter;
    }

    static LaboratoryRecommendationFailure preferenceRequired() {
        return new LaboratoryRecommendationFailure(HttpStatus.CONFLICT, "LABORATORY_PREFERENCE_REQUIRED",
                "먼저 연구실 선호를 저장해 주세요.");
    }

    static LaboratoryRecommendationFailure invalidInput() {
        return new LaboratoryRecommendationFailure(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                "선호 버전은 양의 정수여야 합니다.");
    }

    static LaboratoryRecommendationFailure preferenceChanged() {
        return new LaboratoryRecommendationFailure(HttpStatus.CONFLICT, "LABORATORY_PREFERENCE_CHANGED",
                "저장한 선호가 바뀌었습니다. 현재 선호로 다시 시도해 주세요.");
    }

    static LaboratoryRecommendationFailure reviewChanged() {
        return new LaboratoryRecommendationFailure(HttpStatus.CONFLICT, "LABORATORY_REVIEW_CHANGED",
                "추천에 사용한 연구실이나 후기가 바뀌었습니다. 다시 시도해 주세요.");
    }

    static LaboratoryRecommendationFailure invalid() {
        return new LaboratoryRecommendationFailure(HttpStatus.BAD_GATEWAY, "LABORATORY_RECOMMENDATION_INVALID",
                "후기 요약과 추천의 근거를 확인하지 못했습니다. 다시 시도해 주세요.");
    }

    static LaboratoryRecommendationFailure unavailable() {
        return new LaboratoryRecommendationFailure(HttpStatus.SERVICE_UNAVAILABLE,
                "LABORATORY_RECOMMENDATION_UNAVAILABLE", "현재 연구실 추천을 생성할 수 없습니다.");
    }

    static LaboratoryRecommendationFailure timeout() {
        return new LaboratoryRecommendationFailure(HttpStatus.GATEWAY_TIMEOUT, "LABORATORY_RECOMMENDATION_TIMEOUT",
                "후기 분석 시간이 초과됐습니다. 저장한 선호로 다시 시도해 주세요.");
    }
}
