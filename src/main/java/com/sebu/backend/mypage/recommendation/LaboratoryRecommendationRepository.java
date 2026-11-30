package com.sebu.backend.mypage.recommendation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sebu.backend.laboratoryreview.domain.Atmosphere;
import com.sebu.backend.laboratoryreview.domain.Compensation;
import com.sebu.backend.laboratoryreview.domain.LaboratoryReviewTag;
import com.sebu.backend.laboratoryreview.domain.ResearchIntensity;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.sebu.backend.mypage.recommendation.LaboratoryCandidateSelector.Review;
import static com.sebu.backend.mypage.recommendation.LaboratoryRecommendationModels.*;

@Repository
@Profile("ai-local")
@RequiredArgsConstructor
class LaboratoryRecommendationRepository {
    private static final String REVIEW_QUERY = """
            SELECT r.id, r.laboratory_id, r.created_at, r.research_intensity, r.compensation, r.atmosphere, t.tag
            %s
            FROM laboratory_review r
            JOIN laboratory l ON l.id = r.laboratory_id AND l.deleted_at IS NULL
            LEFT JOIN laboratory_review_tag t ON t.review_id = r.id
            WHERE r.deleted_at IS NULL
            """;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final ObjectMapper json;

    List<Review> activeRatings() {
        return ratings(REVIEW_QUERY.formatted(""), Map.of(), false).stream()
                .map(Rating::review).toList();
    }

    Map<Long, ReviewSnapshot> evidence(List<Long> reviewIds, boolean lock) {
        if (reviewIds.isEmpty()) return Map.of();
        String sql = REVIEW_QUERY.formatted(", r.updated_at, r.content") + " AND r.id IN (:ids)"
                + (lock ? " ORDER BY r.id FOR UPDATE" : "");
        Map<Long, ReviewSnapshot> result = new LinkedHashMap<>();
        for (var rating : ratings(sql, Map.of("ids", reviewIds), true)) {
            result.put(rating.id(), new ReviewSnapshot(rating.review(), rating.updatedAt(), rating.content()));
        }
        return result;
    }

    private List<Rating> ratings(String sql, Map<String, ?> args, boolean withContent) {
        return named.query(sql, args, (ResultSet rows) -> {
            Map<Long, Rating> ratings = new LinkedHashMap<>();
            while (rows.next()) {
                long id = rows.getLong("id");
                var rating = ratings.get(id);
                if (rating == null) {
                    rating = Rating.from(rows, withContent);
                    ratings.put(id, rating);
                }
                String tag = rows.getString("tag");
                if (tag != null) rating.tags().add(LaboratoryReviewTag.valueOf(tag));
            }
            return List.copyOf(ratings.values());
        });
    }

    Laboratory laboratory(long id) {
        return jdbc.query("""
                SELECT l.id, l.name, p.id AS professor_id, p.name AS professor_name,
                       d.id AS department_id, d.name AS department_name
                FROM laboratory l
                JOIN professor p ON p.id = l.professor_id
                JOIN department d ON d.id = l.department_id
                WHERE l.id = ? AND l.deleted_at IS NULL
                """, (rs, row) -> new Laboratory(rs.getString("id"), rs.getString("name"),
                new NamedEntity(rs.getString("professor_id"), rs.getString("professor_name")),
                new NamedEntity(rs.getString("department_id"), rs.getString("department_name"))),
                id).stream().findFirst().orElse(null);
    }

    boolean lockLaboratory(long id) {
        return !jdbc.queryForList("SELECT id FROM laboratory WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                Long.class, id).isEmpty();
    }

    int activeReviewCount(long id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM laboratory_review WHERE laboratory_id = ? AND deleted_at IS NULL",
                Integer.class, id);
    }

    Stored find(long userId, long version) {
        return jdbc.query("""
                SELECT result_json FROM laboratory_recommendation
                WHERE user_id = ? AND preference_version = ?
                """, (rs, row) -> read(rs.getString(1)), userId, version).stream().findFirst().orElse(null);
    }

    void save(long userId, Stored stored) {
        var recommendation = stored.recommendation();
        String payload = write(stored);
        jdbc.update("""
                INSERT INTO laboratory_recommendation (user_id, preference_version, result_json)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE preference_version = ?, result_json = ?
                """, userId, recommendation.preferenceVersion(), payload, recommendation.preferenceVersion(), payload);
    }

    private Stored read(String payload) {
        try {
            return json.readValue(payload, Stored.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Invalid stored laboratory recommendation", exception);
        }
    }

    private String write(Stored stored) {
        try {
            return json.writeValueAsString(stored);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize laboratory recommendation", exception);
        }
    }

    private record Rating(long id, long laboratoryId, LocalDateTime createdAt, LocalDateTime updatedAt,
                          ResearchIntensity intensity, Compensation compensation, Atmosphere atmosphere,
                          Set<LaboratoryReviewTag> tags, String content) {
        static Rating from(ResultSet rows, boolean withContent) throws SQLException {
            return new Rating(rows.getLong("id"), rows.getLong("laboratory_id"),
                    rows.getObject("created_at", LocalDateTime.class),
                    withContent ? rows.getObject("updated_at", LocalDateTime.class) : null,
                    ResearchIntensity.valueOf(rows.getString("research_intensity")),
                    Compensation.valueOf(rows.getString("compensation")),
                    Atmosphere.valueOf(rows.getString("atmosphere")),
                    EnumSet.noneOf(LaboratoryReviewTag.class), withContent ? rows.getString("content") : null);
        }

        Review review() {
            return new Review(id, laboratoryId, createdAt, intensity, compensation, atmosphere, tags);
        }
    }
}
