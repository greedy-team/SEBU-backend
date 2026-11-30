package com.sebu.backend.mypage.recommendation;

import com.sebu.backend.auth.exception.AccessTokenInvalidException;
import com.sebu.backend.global.auth.CurrentUserProvider;
import com.sebu.backend.global.response.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import static com.sebu.backend.mypage.recommendation.LaboratoryPreferenceModels.*;
import static com.sebu.backend.mypage.recommendation.LaboratoryRecommendationModels.GenerateRequest;
import static com.sebu.backend.mypage.recommendation.LaboratoryRecommendationModels.Recommendation;

@RestController
@Profile("ai-local")
@RequiredArgsConstructor
@RequestMapping("/api/v1/users/me")
public class LaboratoryPreferenceController {
    private final CurrentUserProvider currentUser;
    private final LaboratoryPreferenceService preferences;
    private final LaboratoryRecommendationService recommendations;

    @PutMapping("/laboratory-preference")
    public ResponseEntity<ApiResponse<PutResponse>> put(@Valid @RequestBody PutRequest request) {
        Long userId = currentUser.currentUserId().orElseThrow(AccessTokenInvalidException::new);
        return ResponseEntity.ok().header("Cache-Control", "private, no-store")
                .body(ApiResponse.success(new PutResponse(preferences.put(userId, request.selection()))));
    }

    @PostMapping("/laboratory-recommendation")
    public ResponseEntity<ApiResponse<Recommendation>> generate(@Valid @RequestBody GenerateRequest request) {
        Long userId = currentUser.currentUserId().orElseThrow(AccessTokenInvalidException::new);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(ApiResponse.success(recommendations.generate(userId, request.version())));
    }

    @ExceptionHandler(LaboratoryRecommendationFailure.class)
    ResponseEntity<ApiResponse<Void>> failure(LaboratoryRecommendationFailure exception) {
        var response = ResponseEntity.status(exception.status).header(HttpHeaders.CACHE_CONTROL, "private, no-store");
        if (exception.retryAfter != null) response.header(HttpHeaders.RETRY_AFTER, exception.retryAfter.toString());
        return response.body(ApiResponse.failure(exception.code, exception.getMessage()));
    }
}
