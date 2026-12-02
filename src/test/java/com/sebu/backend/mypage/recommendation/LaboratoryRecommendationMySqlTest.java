package com.sebu.backend.mypage.recommendation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.laboratoryreview.domain.Atmosphere;
import com.sebu.backend.laboratoryreview.domain.Compensation;
import com.sebu.backend.laboratoryreview.domain.ResearchIntensity;
import com.sebu.backend.user.domain.AppUser;
import com.sebu.backend.user.repository.AppUserRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.sebu.backend.mypage.recommendation.LaboratoryPreferenceModels.Selection;
import static com.sebu.backend.mypage.recommendation.LaboratoryRecommendationModels.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@Testcontainers(disabledWithoutDocker = true)
class LaboratoryRecommendationMySqlTest {
    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("sebu_lab_recommendation_test");
    private static final String[] MIGRATIONS = {"classpath:db/migration", "classpath:db/ai-local"};
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T04:00:00Z"), ZoneOffset.UTC);
    private static final Selection CHOICE = new Selection(ResearchIntensity.MEDIUM, Compensation.SMALL_AMOUNT,
            Atmosphere.COOPERATIVE, List.of());
    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;
    private static long preservedUser;
    private ClaudeLaboratoryRecommendationClient claude;
    private LaboratoryPreferenceService preferences;
    private LaboratoryRecommendationService service;
    private TransactionTemplate transactions;

    @BeforeAll
    static void migrate() {
        dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(dataSource).locations(MIGRATIONS).target("61").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        preservedUser = user();
        jdbc.update("""
                INSERT INTO laboratory_preference
                    (user_id, preference_version, research_intensity, compensation, atmosphere, updated_at)
                VALUES (?, 1, 'MEDIUM', 'SMALL_AMOUNT', 'COOPERATIVE', CURRENT_TIMESTAMP)
                """, preservedUser);
        jdbc.update("""
                INSERT INTO laboratory_recommendation VALUES (?, 1, '{"reviews":[{"content":"old private text"}]}')
                """, preservedUser);
        Flyway.configure().dataSource(dataSource).locations(MIGRATIONS).load().migrate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM laboratory_recommendation WHERE user_id=?",
                Long.class, preservedUser)).isZero();
    }

    @BeforeEach
    void prepareService() {
        jdbc.update("DELETE FROM laboratory_review");
        var manager = new JdbcTransactionManager(dataSource);
        var users = mock(AppUserRepository.class);
        when(users.findByIdForUpdate(anyLong())).thenReturn(Optional.of(new AppUser("fixture@example.invalid")));
        claude = mock(ClaudeLaboratoryRecommendationClient.class);
        preferences = new LaboratoryPreferenceService(users, jdbc, CLOCK);
        transactions = new TransactionTemplate(manager);
        var repository = new LaboratoryRecommendationRepository(jdbc, new NamedParameterJdbcTemplate(jdbc),
                new ObjectMapper().findAndRegisterModules());
        service = new LaboratoryRecommendationService(preferences, repository, claude, users,
                CLOCK, manager, 5, 5, Duration.ofHours(24));
    }

    @Test
    void upgradePreservesPreferenceAndNoMatchIsCachedWithoutCallingClaude() {
        assertThat(preferences.find(preservedUser).version()).isEqualTo(1);
        assertThat(service.current(preservedUser).recommendation()).isNull();

        Recommendation result = service.generate(preservedUser, 1);
        assertThat(result.status()).isEqualTo(Status.NO_MATCH);
        assertThat(result.laboratory()).isNull();
        assertThat(result.reviewSummary()).isEmpty();
        assertThat(service.generate(preservedUser, 1)).isEqualTo(result);
        verifyNoInteractions(claude);
        long lab = laboratory(0);
        long reviewId = review(lab);
        assertThat(service.current(preservedUser).recommendation()).isNull();
        when(claude.select(any(), anyList())).thenReturn(answer(lab, reviewId));
        assertThat(service.generate(preservedUser, 1).status()).isEqualTo(Status.READY);
    }

    @Test
    void validEvidencePersistsAndCanBeReadOnlyByItsUserUntilTheSourceChanges() {
        long userId = user();
        long otherUser = user();
        long lab = laboratory(0);
        long review = review(lab);
        savePreference(userId, CHOICE);
        when(claude.select(any(), anyList())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            List<ClaudeLaboratoryRecommendationClient.CandidateInput> candidates = call.getArgument(1);
            assertThat(candidates).hasSize(1);
            assertThat(candidates.getFirst().reviews().getFirst().content()).isEmpty();
            return answer(lab, review);
        });

        var result = service.generate(userId, 1);
        String cachedJson = jdbc.queryForObject("SELECT result_json FROM laboratory_recommendation WHERE user_id=?",
                String.class, userId);
        assertThat(cachedJson).doesNotContain("합성 후기입니다", "\"content\"", "\"reviews\"");
        assertThat(result.status()).isEqualTo(Status.READY);
        assertThat(result.laboratory().id()).isEqualTo(Long.toString(lab));
        assertThat(result.laboratory().professor().name()).isNotBlank();
        assertThat(result.reviewSummary()).hasSize(3);
        assertThat(result.matchedPreferences()).hasSize(3);
        assertThat(service.current(userId).recommendation()).isEqualTo(result);
        assertThat(service.current(otherUser).recommendation()).isNull();
        assertThat(service.generate(userId, 1)).isEqualTo(result);

        review(lab);
        assertThat(service.current(userId).recommendation()).isNull();
        var refreshed = service.generate(userId, 1);
        assertThat(refreshed.totalReviewCount()).isEqualTo(2);
        assertThat(refreshed.analyzedReviewCount()).isEqualTo(2);
        jdbc.update("UPDATE laboratory_review SET content = ? WHERE id = ?", "합성 후기 내용 수정", review);
        assertThat(service.current(userId).recommendation()).isNull();
        verify(claude, times(2)).select(any(), anyList());
    }

    @Test
    void newHigherRankedLabInvalidatesUnchangedPreviousChoice() {
        long student = user();
        long oldLab = laboratory(1);
        long oldReview = review(oldLab);
        jdbc.update("UPDATE laboratory_review SET compensation='NONE' WHERE id=?", oldReview);
        savePreference(student, CHOICE);
        when(claude.select(any(), anyList())).thenReturn(answer(oldLab, oldReview));
        assertThat(service.generate(student, 1).laboratory().id()).isEqualTo(Long.toString(oldLab));
        long betterLab = laboratory(0);
        long newReview = review(betterLab);
        assertThat(service.current(student).recommendation()).isNull();
        when(claude.select(any(), anyList())).thenReturn(answer(betterLab, newReview));
        assertThat(service.generate(student, 1).laboratory().id()).isEqualTo(Long.toString(betterLab));
    }

    @Test
    void acceptsOneGroundedSentenceAndRegeneratesUnversionedCachedSummaries() {
        long userId = user();
        long lab = laboratory(0);
        long reviewId = review(lab);
        savePreference(userId, CHOICE);
        var shortAnswer = new ModelAnswer(lab, List.of("한 작성자는 분위기를 협력적으로 평가했다."),
                List.of(new Evidence(0, List.of(reviewId))), "후기 한 건에서 선택한 분위기가 일치합니다.");
        when(claude.select(any(), anyList())).thenReturn(shortAnswer);
        assertThat(service.generate(userId, 1).reviewSummary()).hasSize(1);
        jdbc.update("UPDATE laboratory_recommendation SET result_json=JSON_REMOVE(result_json, '$.promptVersion') WHERE user_id=?", userId);
        assertThat(service.current(userId).recommendation()).isNull();
        assertThat(service.generate(userId, 1).reviewSummary()).isEqualTo(shortAnswer.reviewSummary());
        verify(claude, times(2)).select(any(), anyList());
    }

    @Test
    void rejectsForeignEvidenceAndPreservesTheSavedPreferenceOnFailure() {
        long userId = user();
        long lab = laboratory(0);
        review(lab);
        long unrelatedReview = review(laboratory(1));
        savePreference(userId, CHOICE);
        when(claude.select(any(), anyList())).thenReturn(answer(lab, unrelatedReview));

        assertThatThrownBy(() -> service.generate(userId, 1))
                .isInstanceOfSatisfying(LaboratoryRecommendationFailure.class, error -> {
                    assertThat(error.status).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(error.code).isEqualTo("LABORATORY_RECOMMENDATION_INVALID");
                });
        assertThat(service.current(userId).preference().version()).isEqualTo(1);
        assertThat(service.current(userId).recommendation()).isNull();
    }

    @Test
    void rejectsResultWhenPreferenceOrSelectedReviewChangesDuringClaude() {
        long userId = user();
        long lab = laboratory(0);
        long review = review(lab);
        savePreference(userId, CHOICE);
        when(claude.select(any(), anyList())).thenAnswer(call -> {
            savePreference(userId, new Selection(ResearchIntensity.HIGH, Compensation.SMALL_AMOUNT,
                    Atmosphere.COOPERATIVE, List.of()));
            return answer(lab, review);
        });
        assertThatThrownBy(() -> service.generate(userId, 1))
                .isInstanceOfSatisfying(LaboratoryRecommendationFailure.class,
                        error -> assertThat(error.code).isEqualTo("LABORATORY_PREFERENCE_CHANGED"));

        when(claude.select(any(), anyList())).thenAnswer(call -> {
            jdbc.update("UPDATE laboratory_review SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", review);
            return answer(lab, review);
        });
        assertThatThrownBy(() -> service.generate(userId, 2))
                .isInstanceOfSatisfying(LaboratoryRecommendationFailure.class,
                        error -> assertThat(error.code).isEqualTo("LABORATORY_REVIEW_CHANGED"));
        assertThat(service.current(userId).recommendation()).isNull();
    }

    @Test
    void rejectsRepeatedSummarySentencesEvenWhenAllEvidenceIdsAreValid() {
        long userId = user();
        long lab = laboratory(0);
        long reviewId = review(lab);
        savePreference(userId, CHOICE);
        var valid = answer(lab, reviewId);
        String sentence = valid.reviewSummary().getFirst();
        when(claude.select(any(), anyList())).thenReturn(new ModelAnswer(lab,
                List.of(sentence, valid.reviewSummary().get(1), " " + sentence),
                valid.summaryEvidence(), valid.recommendationReason()));

        assertThatThrownBy(() -> service.generate(userId, 1))
                .isInstanceOfSatisfying(LaboratoryRecommendationFailure.class,
                        error -> assertThat(error.code).isEqualTo("LABORATORY_RECOMMENDATION_INVALID"));
        assertThat(service.current(userId).recommendation()).isNull();
    }

    @Test
    void displaysBothCompensationRatingsAndCitesBothReviewsWhenExperiencesDiffer() {
        long userId = user();
        long lab = laboratory(0);
        long first = review(lab);
        long second = review(lab);
        jdbc.update("UPDATE laboratory_review SET compensation='NONE' WHERE id=?", second);
        savePreference(userId, CHOICE);
        when(claude.select(any(), anyList())).thenReturn(answer(lab, first));

        var result = service.generate(userId, 1);
        assertThat(result.reviewSummary().get(2)).contains("‘없음’ 1건", "‘소액’ 1건");
        assertThat(result.summaryEvidence().get(2).reviewIds()).containsExactly(first, second);
        assertThat(service.current(userId).recommendation()).isEqualTo(result);
    }

    @Test
    void deletingReviewLeavesNoOriginalTextInEitherStudentsCache() {
        long first = user();
        long second = user();
        long lab = laboratory(0);
        long source = review(lab);
        String marker = "비공개 합성 원문 개인 식별 메모";
        jdbc.update("UPDATE laboratory_review SET content=? WHERE id=?", marker, source);
        when(claude.select(any(), anyList())).thenReturn(answer(lab, source));
        for (long student : List.of(first, second)) {
            savePreference(student, CHOICE);
            service.generate(student, 1);
        }
        jdbc.update("UPDATE laboratory_review SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", source);
        for (long student : List.of(first, second)) {
            assertThat(service.current(student).recommendation()).isNull();
            assertThat(jdbc.queryForObject("SELECT result_json FROM laboratory_recommendation WHERE user_id=?",
                    String.class, student)).doesNotContain(marker, "\"content\"");
        }
    }

    @Test
    void concurrentRequestsShareProviderFailureAndLaterRetrySucceeds() throws Exception {
        long userId = user();
        long lab = laboratory(0);
        long reviewId = review(lab);
        savePreference(userId, CHOICE);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(claude.select(any(), anyList())).thenAnswer(call -> {
            entered.countDown();
            if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("timeout");
            throw LaboratoryRecommendationFailure.unavailable();
        }).thenReturn(answer(lab, reviewId));
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> service.generate(userId, 1));
            assertThat(entered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var second = new java.util.concurrent.FutureTask<>(() -> service.generate(userId, 1));
            Thread waiter = Thread.ofPlatform().start(second);
            try {
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5))
                        .until(() -> waiter.getState() == Thread.State.WAITING);
            } finally {
                release.countDown();
            }
            for (var call : List.of(first, second)) {
                assertThatThrownBy(() -> call.get(10, java.util.concurrent.TimeUnit.SECONDS))
                        .hasCauseInstanceOf(LaboratoryRecommendationFailure.class);
            }
            verify(claude).select(any(), anyList());
            assertThat(service.generate(userId, 1).status()).isEqualTo(Status.READY);
        }
    }

    private void savePreference(long id, Selection selection) {
        transactions.executeWithoutResult(status -> preferences.put(id, selection));
    }

    private static long user() {
        String email = UUID.randomUUID() + "@example.invalid";
        jdbc.update("INSERT INTO app_user(email) VALUES (?)", email);
        return jdbc.queryForObject("SELECT id FROM app_user WHERE email=?", Long.class, email);
    }

    private long laboratory(int offset) {
        return jdbc.queryForObject("SELECT id FROM laboratory WHERE deleted_at IS NULL ORDER BY id LIMIT 1 OFFSET ?",
                Long.class, offset);
    }

    private long review(long lab) {
        long author = user();
        jdbc.update("""
                INSERT INTO laboratory_review
                    (laboratory_id, author_id, category, research_intensity, compensation, atmosphere,
                     content, participation_year, participation_term)
                VALUES (?, ?, 'RESEARCH_ENVIRONMENT', 'MEDIUM', 'SMALL_AMOUNT', 'COOPERATIVE',
                        '팀 분위기가 협력적이라는 합성 후기입니다.', 2026, 'FIRST_SEMESTER')
                """, lab, author);
        return jdbc.queryForObject("SELECT id FROM laboratory_review WHERE author_id=?", Long.class, author);
    }

    private ModelAnswer answer(long lab, long review) {
        return new ModelAnswer(lab, List.of("연구 강도가 보통이었습니다.", "협력적이라는 후기가 있었습니다.",
                "인건비가 소액으로 기록됐습니다."),
                List.of(new Evidence(0, List.of(review)), new Evidence(1, List.of(review)),
                        new Evidence(2, List.of(review))), "보통 연구 강도와 협력적인 분위기가 선호와 일치했습니다.");
    }
}
