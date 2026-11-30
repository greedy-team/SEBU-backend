package com.sebu.backend.mypage.recommendation;

import com.sebu.backend.auth.exception.AccessTokenInvalidException;
import com.sebu.backend.user.repository.AppUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import com.sebu.backend.laboratoryreview.domain.*;
import static com.sebu.backend.mypage.recommendation.LaboratoryPreferenceModels.*;

/** All writes serialize on the existing account row, including the first insert. */
@Service
@Profile("ai-local")
@RequiredArgsConstructor
public class LaboratoryPreferenceService {
    private final AppUserRepository users;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public void deleteForAccount(Long userId) {
        jdbc.update("DELETE FROM laboratory_preference WHERE user_id=?", userId);
    }

    @Transactional
    public Preference put(Long userId, Selection selection) {
        users.findByIdForUpdate(userId).filter(user -> !user.isDeleted())
                .orElseThrow(AccessTokenInvalidException::new);
        Preference previous = find(userId);
        if (previous != null && previous.selection().equals(selection)) {
            return previous;
        }
        long version = previous == null ? 1 : Math.incrementExact(previous.version());
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (previous == null) {
            jdbc.update("""
                    INSERT INTO laboratory_preference
                    (user_id, preference_version, research_intensity, compensation, atmosphere, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, userId, version, selection.researchIntensity().name(), selection.compensation().name(),
                    selection.atmosphere().name(), Timestamp.from(now));
        } else {
            jdbc.update("""
                    UPDATE laboratory_preference SET preference_version=?, research_intensity=?,
                    compensation=?, atmosphere=?, updated_at=? WHERE user_id=?
                    """, version, selection.researchIntensity().name(), selection.compensation().name(),
                    selection.atmosphere().name(), Timestamp.from(now), userId);
            jdbc.update("DELETE FROM laboratory_preference_tag WHERE user_id=?", userId);
        }
        for (var tag : selection.tags()) {
            jdbc.update("INSERT INTO laboratory_preference_tag(user_id, tag) VALUES (?, ?)", userId, tag.name());
        }
        return new Preference(version, selection.researchIntensity(), selection.compensation(),
                selection.atmosphere(), selection.tags(), now.atOffset(ZoneOffset.UTC));
    }

    @Transactional(readOnly = true)
    public Preference find(Long userId) {
        List<Preference> rows = jdbc.query("SELECT * FROM laboratory_preference WHERE user_id=?",
                (rs, index) -> new Preference(rs.getLong("preference_version"),
                        ResearchIntensity.valueOf(rs.getString("research_intensity")),
                        Compensation.valueOf(rs.getString("compensation")),
                        Atmosphere.valueOf(rs.getString("atmosphere")), List.of(),
                        rs.getTimestamp("updated_at").toInstant().atOffset(ZoneOffset.UTC)), userId);
        if (rows.isEmpty()) return null;
        var tags = jdbc.query("SELECT tag FROM laboratory_preference_tag WHERE user_id=? ORDER BY tag",
                (rs, index) -> LaboratoryReviewTag.valueOf(rs.getString(1)), userId);
        var row = rows.getFirst();
        return new Preference(row.version(), row.researchIntensity(), row.compensation(),
                row.atmosphere(), tags, row.updatedAt());
    }
}
