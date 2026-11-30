package com.sebu.backend.news;

import com.sebu.backend.global.response.ApiResponse;
import com.sebu.backend.news.NewsModels.Detail;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/v1/news/articles")
@Profile("ai-local")
@ConditionalOnProperty(name = "app.news.enabled", havingValue = "true")
class NewsController {
    private final NewsService news;
    private final NewsComparisonService comparison;

    NewsController(NewsService news, NewsComparisonService comparison) {
        this.news = news;
        this.comparison = comparison;
    }

    record ImportRequest(@Schema(example = "https://360info.org/theres-only-so-much-a-robot-can-do/") String url) {}

    record ImportResponse(long id, String originalUrl) {}

    @Operation(summary = "로컬에서 기사 URL 1건 수집·요약",
            description = "등록 응답의 ID를 상세 GET에 넣으면 요약, 키워드, 연결 분야와 연구실을 볼 수 있습니다.")
    @PostMapping(path = "/import", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ApiResponse<ImportResponse>> importArticle(@RequestBody ImportRequest request) {
        var result = news.importArticle(request.url());
        var data = ApiResponse.success(new ImportResponse(result.id(), result.originalUrl()));
        if (result.existing()) return ResponseEntity.ok(data);
        return ResponseEntity.created(URI.create("/api/v1/news/articles/" + result.id())).body(data);
    }

    @Operation(summary = "로컬 저장 기사 재분석",
            description = "저장된 원문으로 다시 분석합니다. 새 분석이 성공하면 같은 기사 ID의 요약, 분야, 추천 연구실이 갱신됩니다.")
    @PostMapping("/{articleId}/reanalyze")
    ApiResponse<Detail> reanalyze(@PathVariable long articleId) {
        if (articleId <= 0) throw invalidInput();
        return ApiResponse.success(news.reanalyze(articleId));
    }

    @Operation(summary = "저장된 Claude 추천과 로컬 임베딩 추천 비교",
            description = "기존 요약을 재사용하고 저장된 원문으로 분야를 비교합니다. 기사와 추천 데이터는 갱신하지 않습니다.")
    @PostMapping("/{articleId}/compare-mapping")
    ApiResponse<NewsComparisonService.Comparison> compareMapping(@PathVariable long articleId) {
        if (articleId <= 0) throw invalidInput();
        return ApiResponse.success(comparison.compare(articleId));
    }

    @Operation(summary = "저장된 뉴스 기사 목록", description = "q를 입력하면 기사 제목과 키워드를 검색합니다.")
    @GetMapping
    ApiResponse<NewsService.Page> list(@RequestParam(required = false) String category,
                                      @RequestParam(required = false) Long excludeArticleId,
                                      @RequestParam(required = false) String q,
                                      @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "20") int size) {
        String keyword = q == null || q.isBlank() ? null : q.strip();
        if (page < 0 || size < 1 || size > 50 || (excludeArticleId != null && excludeArticleId <= 0)
                || (keyword != null && keyword.length() > 100)
                || (category != null && !java.util.Set.of(
                "AI_DATA", "ROBOTICS", "BIO_HEALTH", "COMMUNICATION_SYSTEMS").contains(category))) {
            throw invalidInput();
        }
        return ApiResponse.success(news.list(category, excludeArticleId, keyword, page, size));
    }

    @Operation(summary = "저장된 기사 요약과 연결 연구실")
    @GetMapping("/{articleId}")
    ApiResponse<Detail> detail(@PathVariable long articleId) {
        if (articleId <= 0) throw invalidInput();
        return ApiResponse.success(news.detail(articleId));
    }

    @Operation(summary = "저장된 기사 키워드로 일러스트 생성", description = "regenerate=true이면 기존 그림을 새로 생성해 교체합니다.")
    @PostMapping("/{articleId}/illustration")
    ResponseEntity<Void> generateIllustration(@PathVariable long articleId, @RequestParam(defaultValue = "false") boolean regenerate) {
        if (articleId <= 0) throw invalidInput();
        news.generateIllustration(articleId, regenerate);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "저장된 기사 SVG 일러스트 조회")
    @GetMapping(path = "/{articleId}/illustration.svg", produces = "image/svg+xml")
    ResponseEntity<byte[]> illustration(@PathVariable long articleId) {
        if (articleId <= 0) throw invalidInput();
        return news.illustration(articleId).map(svg -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType("image/svg+xml"))
                        .header("Content-Security-Policy", "default-src 'none'; sandbox")
                        .body(svg.getBytes(StandardCharsets.UTF_8)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @ExceptionHandler(NewsFailure.class)
    ResponseEntity<ApiResponse<Void>> failure(NewsFailure failure) {
        return ResponseEntity.status(failure.status).body(ApiResponse.failure(failure.code, failure.getMessage()));
    }

    @ExceptionHandler({org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalidRequest() {
        return failure(invalidInput());
    }

    @ExceptionHandler({org.springframework.dao.DataAccessException.class, IllegalStateException.class})
    ResponseEntity<ApiResponse<Void>> storageFailure() {
        return failure(new NewsFailure(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_SERVER_ERROR",
                "기사 데이터를 처리하지 못했습니다."));
    }

    private NewsFailure invalidInput() {
        return new NewsFailure(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "기사 요청 값의 형식과 범위를 확인해 주세요.");
    }
}
