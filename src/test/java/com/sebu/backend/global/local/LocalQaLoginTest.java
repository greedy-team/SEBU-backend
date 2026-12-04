package com.sebu.backend.global.local;

import com.sebu.backend.auth.config.AuthCookieProperties;
import com.sebu.backend.auth.controller.AuthCookieFactory;
import com.sebu.backend.auth.service.AuthSessionIssuer;
import com.sebu.backend.auth.service.AuthSessionService;
import com.sebu.backend.global.auth.CookieAccessTokenResolver;
import com.sebu.backend.global.auth.CsrfCookieSupport;
import com.sebu.backend.user.domain.AppUser;
import com.sebu.backend.user.repository.AppUserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalQaLoginTest {
    final AppUserRepository users = mock(AppUserRepository.class);
    final AuthSessionIssuer issuer = mock(AuthSessionIssuer.class);
    final CsrfCookieSupport csrf = mock(CsrfCookieSupport.class);
    final Clock clock = Clock.fixed(Instant.parse("2026-12-04T05:00:00Z"), ZoneOffset.UTC);
    final LocalQaSessionService service = new LocalQaSessionService(users, issuer, clock);
    final AuthSessionService.LoginSession session = session();

    private static AuthSessionService.LoginSession session() {
        var session = mock(AuthSessionService.LoginSession.class);
        when(session.accessToken()).thenReturn("test-access");
        when(session.expiresIn()).thenReturn(1800L);
        when(session.refreshToken()).thenReturn("test-refresh");
        when(session.refreshExpiresIn()).thenReturn(43200L);
        when(session.userId()).thenReturn(90010L);
        return session;
    }

    @Test
    void issuesNormalRefreshableSessionOnlyForFixedSyntheticUser() {
        AppUser qa = mock(AppUser.class);
        when(qa.getEmail()).thenReturn("qa90010@example.invalid");
        when(users.findByIdForUpdate(90010L)).thenReturn(Optional.of(qa));
        when(issuer.issue(qa, false, LocalDateTime.now(clock))).thenReturn(session);
        assertThat(service.login()).isEqualTo(session);
        verify(users).findByIdForUpdate(90010L);
        verify(issuer).issue(qa, false, LocalDateTime.now(clock));
    }

    @Test
    void missingDeletedOrSchoolUserCannotBecomeLocalQa() {
        when(users.findByIdForUpdate(90010L)).thenReturn(Optional.empty());
        assertThatThrownBy(service::login).isInstanceOf(ResponseStatusException.class);
        var schoolUser = AppUser.sejong("test-school-user");
        when(users.findByIdForUpdate(90010L)).thenReturn(Optional.of(schoolUser));
        assertThatThrownBy(service::login).isInstanceOf(ResponseStatusException.class);
        AppUser deleted = mock(AppUser.class);
        when(deleted.isDeleted()).thenReturn(true);
        when(users.findByIdForUpdate(90010L)).thenReturn(Optional.of(deleted));
        assertThatThrownBy(service::login).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(issuer);
    }

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withUserConfiguration(LocalQaAuthController.class, LocalQaSessionService.class)
                .withBean(AppUserRepository.class, () -> users)
                .withBean(AuthSessionIssuer.class, () -> issuer)
                .withBean(Clock.class, () -> clock)
                .withBean(AuthCookieFactory.class, () -> new AuthCookieFactory(new AuthCookieProperties(false)))
                .withBean(CsrfCookieSupport.class, () -> csrf);
    }

    @Test
    void endpointRequiresLocalProfileAndExplicitLocalSetting() {
        context().withPropertyValues("app.auth.local-qa.enabled=true").run(c ->
                assertThat(c).doesNotHaveBean(LocalQaAuthController.class).doesNotHaveBean(LocalQaSessionService.class));
        context().withInitializer(c -> c.getEnvironment().setActiveProfiles("ai-local")).run(c ->
                assertThat(c).doesNotHaveBean(LocalQaAuthController.class).doesNotHaveBean(LocalQaSessionService.class));
        context().withInitializer(c -> c.getEnvironment().setActiveProfiles("ai-local"))
                .withPropertyValues("app.auth.local-qa.enabled=true").run(c ->
                        assertThat(c).hasSingleBean(LocalQaAuthController.class).hasSingleBean(LocalQaSessionService.class));
    }

    @Test
    void controllerRenewsCsrfAndReturnsHttpOnlyAccessAndRefreshCookies() {
        var sessions = mock(LocalQaSessionService.class);
        when(sessions.login()).thenReturn(session);
        var controller = new LocalQaAuthController(sessions, new AuthCookieFactory(new AuthCookieProperties(false)), csrf);
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        var result = controller.login(request, response);
        assertThat(result.getHeaders().getCacheControl()).contains("no-store");
        assertThat(result.getHeaders().get("Set-Cookie")).anySatisfy(cookie ->
                assertThat(cookie).contains("refresh_token=test-refresh", "HttpOnly", "Path=/api/v1/auth", "Max-Age=43200"));
        assertThat(result.getHeaders().get("Set-Cookie")).anySatisfy(cookie ->
                assertThat(cookie).contains("access_token=test-access", "HttpOnly", "Path=/api/v1", "Max-Age=1800"));
        verify(csrf).renew(request, response);
    }

    @Test
    void expiredAccessCookieCannotBlockLocalLoginButStillProtectsOtherPaths() {
        var request = new MockHttpServletRequest("POST", "/api/v1/auth/local-qa/login");
        request.setCookies(new Cookie(AuthCookieFactory.ACCESS_COOKIE, "expired-token"));
        assertThat(new CookieAccessTokenResolver().resolve(request)).isNull();
        request.setRequestURI("/api/v1/users/me/lab-chat/messages");
        assertThat(new CookieAccessTokenResolver().resolve(request)).isEqualTo("expired-token");
    }
}
