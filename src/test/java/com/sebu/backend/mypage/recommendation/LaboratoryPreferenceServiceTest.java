package com.sebu.backend.mypage.recommendation;

import com.sebu.backend.auth.exception.AccessTokenInvalidException;
import com.sebu.backend.user.domain.AppUser;
import com.sebu.backend.user.repository.AppUserRepository;
import com.sebu.backend.laboratoryreview.domain.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.time.*;
import java.util.List;
import java.util.Optional;
import static com.sebu.backend.mypage.recommendation.LaboratoryPreferenceModels.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class LaboratoryPreferenceServiceTest {
    AppUserRepository users = mock(AppUserRepository.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    Clock clock = Clock.fixed(Instant.parse("2026-11-26T09:00:00Z"), ZoneOffset.UTC);
    LaboratoryPreferenceService service;
    Selection selection = new Selection(ResearchIntensity.MEDIUM, Compensation.SMALL_AMOUNT,
            Atmosphere.COOPERATIVE, List.of(LaboratoryReviewTag.ACTIVE_FEEDBACK));

    @BeforeEach
    void setUp() {
        service = spy(new LaboratoryPreferenceService(users, jdbc, clock));
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(new AppUser("test@example.com")));
    }

    @Test
    void createsFirstPreferenceUsingAccountLock() {
        doReturn(null).when(service).find(1L);
        var result = service.put(1L, selection);
        assertThat(result.version()).isEqualTo(1);
        assertThat(result.updatedAt().toInstant()).isEqualTo(clock.instant());
        verify(users).findByIdForUpdate(1L);
        verify(jdbc).update(contains("INSERT INTO laboratory_preference\n"), eq(1L), eq(1L),
                eq("MEDIUM"), eq("SMALL_AMOUNT"), eq("COOPERATIVE"), any(java.sql.Timestamp.class));
    }

    @Test
    void sameSelectionPreservesVersionAndTimestampWithoutWriting() {
        var previous = new Preference(7, selection.researchIntensity(), selection.compensation(),
                selection.atmosphere(), selection.tags(), OffsetDateTime.parse("2026-11-25T00:00:00Z"));
        doReturn(previous).when(service).find(1L);
        assertThat(service.put(1L, selection)).isSameAs(previous);
        verifyNoInteractions(jdbc);
    }

    @Test
    void rejectsDeletedAccountBeforeAccessingPreference() {
        var user = new AppUser("deleted@example.com");
        user.withdraw(LocalDateTime.of(2026, 11, 25, 0, 0));
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(user));
        assertThatThrownBy(() -> service.put(1L, selection)).isInstanceOf(AccessTokenInvalidException.class);
        verifyNoInteractions(jdbc);
    }
}
