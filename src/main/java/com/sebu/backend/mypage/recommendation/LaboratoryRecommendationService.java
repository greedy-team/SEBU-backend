package com.sebu.backend.mypage.recommendation;

import com.sebu.backend.auth.exception.AccessTokenInvalidException;
import com.sebu.backend.user.repository.AppUserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

import static com.sebu.backend.mypage.recommendation.LaboratoryCandidateSelector.Candidate;
import static com.sebu.backend.mypage.recommendation.LaboratoryPreferenceModels.Preference;
import static com.sebu.backend.mypage.recommendation.LaboratoryRecommendationModels.*;

@Service
@Profile("ai-local")
public class LaboratoryRecommendationService {
    private final LaboratoryPreferenceService preferences;
    private final LaboratoryRecommendationRepository repository;
    private final ClaudeLaboratoryRecommendationClient claude;
    private final AppUserRepository users;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final int reviewLimit;
    private final int candidateLimit;
    private final Duration validity;
    private record RequestKey(long userId, long version) {}
    private final Map<RequestKey, CompletableFuture<Recommendation>> inFlight = new ConcurrentHashMap<>();

    LaboratoryRecommendationService(LaboratoryPreferenceService preferences,
                                    LaboratoryRecommendationRepository repository,
                                    ClaudeLaboratoryRecommendationClient claude, AppUserRepository users,
                                    Clock clock, PlatformTransactionManager manager,
                                    @Value("${app.laboratory-recommendation.review-limit:5}") int reviewLimit,
                                    @Value("${app.laboratory-recommendation.candidate-limit:5}") int candidateLimit,
                                    @Value("${app.laboratory-recommendation.validity:24h}") Duration validity) {
        if (reviewLimit < 1 || reviewLimit > 5 || candidateLimit < 1 || candidateLimit > 5
                || validity.isZero() || validity.isNegative()) {
            throw new IllegalArgumentException("Invalid laboratory recommendation limits");
        }
        this.preferences = preferences;
        this.repository = repository;
        this.claude = claude;
        this.users = users;
        this.clock = clock;
        this.transactions = new TransactionTemplate(manager);
        this.reviewLimit = reviewLimit;
        this.candidateLimit = candidateLimit;
        this.validity = validity;
    }

    @Transactional(readOnly = true)
    public MyPageSelection current(long userId) {
        Preference preference = preferences.find(userId);
        return new MyPageSelection(preference, preference == null ? null : reusable(userId, preference.version()));
    }

    Recommendation generate(long userId, long version) {
        var key = new RequestKey(userId, version);
        var owner = new CompletableFuture<Recommendation>();
        var existing = inFlight.putIfAbsent(key, owner);
        if (existing != null) {
            try {
                return existing.join();
            } catch (CompletionException failure) {
                if (failure.getCause() instanceof RuntimeException cause) throw cause;
                throw failure;
            }
        }
        try {
            Recommendation result = generateOnce(userId, version);
            owner.complete(result);
            return result;
        } catch (RuntimeException | Error failure) {
            owner.completeExceptionally(failure);
            throw failure;
        } finally {
            inFlight.remove(key, owner);
        }
    }

    private Recommendation generateOnce(long userId, long version) {
        Input input = Objects.requireNonNull(transactions.execute(status -> prepare(userId, version)));
        if (input.cached() != null) return input.cached();
        ModelAnswer answer = input.candidates().isEmpty() ? null : claude.select(input.preference().selection(),
                input.candidates().stream().map(candidate -> modelInput(candidate, input.evidence())).toList());
        Candidate choice = input.candidates().isEmpty() ? null : validate(answer, input);
        return transactions.execute(status -> save(userId, version, input, answer, choice));
    }

    private Input prepare(long userId, long version) {
        Preference preference = requirePreference(userId, version);
        Recommendation cached = reusable(userId, version);
        if (cached != null) return new Input(preference, cached, List.of(), Map.of());
        var candidates = LaboratoryCandidateSelector.select(preference.selection(), repository.activeRatings(),
                reviewLimit, candidateLimit);
        var reviewIds = candidates.stream().flatMap(candidate -> candidate.reviews().stream())
                .map(LaboratoryCandidateSelector.Review::id).toList();
        return new Input(preference, null, candidates, repository.evidence(reviewIds, false));
    }

    private ClaudeLaboratoryRecommendationClient.CandidateInput modelInput(Candidate candidate,
                                                                            Map<Long, ReviewSnapshot> evidence) {
        var reviews = candidate.reviews().stream().map(review -> {
            ReviewSnapshot snapshot = evidence.get(review.id());
            if (snapshot == null || !snapshot.review().equals(review)) {
                throw LaboratoryRecommendationFailure.reviewChanged();
            }
            return new ClaudeLaboratoryRecommendationClient.ReviewInput(review.id(), review.researchIntensity().name(),
                    review.compensation().name(), review.atmosphere().name(),
                    review.tags().stream().map(Enum::name).sorted().toList(), snapshot.content());
        }).toList();
        return new ClaudeLaboratoryRecommendationClient.CandidateInput(candidate.laboratoryId(), reviews);
    }

    private Candidate validate(ModelAnswer answer, Input input) {
        if (answer == null || answer.reviewSummary() == null || answer.summaryEvidence() == null
                || answer.recommendationReason() == null) throw LaboratoryRecommendationFailure.invalid();
        if (answer.laboratoryId() == null) {
            if (!answer.reviewSummary().isEmpty() || !answer.summaryEvidence().isEmpty()
                    || !answer.recommendationReason().isBlank()) throw LaboratoryRecommendationFailure.invalid();
            return null;
        }
        var candidate = input.candidates().stream()
                .filter(value -> value.laboratoryId() == answer.laboratoryId()).findFirst()
                .orElseThrow(LaboratoryRecommendationFailure::invalid);
        int sentenceCount = answer.reviewSummary().size();
        if (candidate.matchedPreferences().isEmpty() || sentenceCount < 1 || sentenceCount > 3
                || answer.summaryEvidence().size() != sentenceCount || !validText(answer.recommendationReason(), 600)
                || answer.reviewSummary().stream().anyMatch(sentence -> !validText(sentence, 400))
                || answer.reviewSummary().stream().map(String::strip).distinct().count() != sentenceCount) {
            throw LaboratoryRecommendationFailure.invalid();
        }
        Set<Long> knownIds = candidate.reviews().stream().map(LaboratoryCandidateSelector.Review::id)
                .collect(Collectors.toSet());
        Set<Integer> indexes = new HashSet<>();
        for (var source : answer.summaryEvidence()) {
            if (source == null || source.sentenceIndex() < 0 || source.sentenceIndex() >= sentenceCount
                    || !indexes.add(source.sentenceIndex()) || source.reviewIds() == null || source.reviewIds().isEmpty()
                    || source.reviewIds().size() != new HashSet<>(source.reviewIds()).size()
                    || !knownIds.containsAll(source.reviewIds())) {
                throw LaboratoryRecommendationFailure.invalid();
            }
        }
        return candidate;
    }

    private boolean validText(String value, int maximumLength) {
        return value != null && !value.isBlank() && value.length() <= maximumLength
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private Recommendation save(long userId, long version, Input input, ModelAnswer answer, Candidate choice) {
        users.findByIdForUpdate(userId).filter(user -> !user.isDeleted())
                .orElseThrow(AccessTokenInvalidException::new);
        requirePreference(userId, version);

        List<ReviewSnapshot> selected = choice == null ? List.of() : choice.reviews().stream()
                .map(review -> input.evidence().get(review.id())).toList();
        if (choice != null && (!repository.lockLaboratory(choice.laboratoryId()) || !sameReviews(selected, true))) {
            throw LaboratoryRecommendationFailure.reviewChanged();
        }

        Recommendation cached = reusable(userId, version);
        if (cached != null) return cached;
        var now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        Recommendation recommendation;
        if (choice == null) {
            recommendation = Recommendation.noMatch(version, now);
        } else {
            Laboratory laboratory = repository.laboratory(choice.laboratoryId());
            if (laboratory == null) throw LaboratoryRecommendationFailure.reviewChanged();
            answer = answer.withObservedCompensation(selected);
            recommendation = new Recommendation(Status.READY, version, now, laboratory,
                    answer.reviewSummary().stream().map(String::strip).toList(),
                    answer.summaryEvidence().stream().sorted(Comparator.comparingInt(Evidence::sentenceIndex)).toList(),
                    answer.recommendationReason().strip(), choice.matchedPreferences(),
                    repository.activeReviewCount(choice.laboratoryId()), selected.size());
        }
        repository.save(userId, new Stored(recommendation, selected.stream().map(ReviewRevision::of).toList(), ClaudeLaboratoryRecommendationClient.PROMPT_VERSION));
        return recommendation;
    }

    private Preference requirePreference(long userId, long version) {
        Preference preference = preferences.find(userId);
        if (preference == null) throw LaboratoryRecommendationFailure.preferenceRequired();
        if (preference.version() != version) throw LaboratoryRecommendationFailure.preferenceChanged();
        return preference;
    }

    private Recommendation reusable(long userId, long version) {
        Stored stored = repository.find(userId, version);
        if (stored == null || !ClaudeLaboratoryRecommendationClient.PROMPT_VERSION.equals(stored.promptVersion())) return null;
        Recommendation result = stored.recommendation();
        if (!clock.instant().isBefore(result.generatedAt().toInstant().plus(validity))) return null;
        if (result.status() == Status.NO_MATCH) return result;
        long laboratoryId = Long.parseLong(result.laboratory().id());
        Laboratory laboratory = repository.laboratory(laboratoryId);
        if (laboratory == null || stored.revisions() == null) return null;
        var snapshots = repository.evidence(stored.revisions().stream().map(ReviewRevision::id).toList(), false);
        for (ReviewRevision revision : stored.revisions()) {
            var source = snapshots.get(revision.id());
            if (source == null || !revision.equals(ReviewRevision.of(source))) return null;
        }
        return result.withLaboratory(laboratory, repository.activeReviewCount(laboratoryId));
    }

    private boolean sameReviews(List<ReviewSnapshot> expected, boolean lock) {
        var ids = expected.stream().map(snapshot -> snapshot.review().id()).toList();
        var current = repository.evidence(ids, lock);
        return expected.stream().allMatch(snapshot -> snapshot.equals(current.get(snapshot.review().id())));
    }

    private record Input(Preference preference, Recommendation cached, List<Candidate> candidates,
                         Map<Long, ReviewSnapshot> evidence) {}
}
