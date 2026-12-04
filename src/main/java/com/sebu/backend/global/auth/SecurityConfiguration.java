package com.sebu.backend.global.auth;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.sebu.backend.auth.config.AuthCookieProperties;
import com.sebu.backend.auth.config.AuthTransportProperties;
import com.sebu.backend.auth.config.AuthCsrfProperties;
import com.sebu.backend.auth.config.TokenProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.time.Instant;
import java.util.List;

import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.security.config.Customizer.withDefaults;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
        TokenProperties.class,
        AuthCookieProperties.class,
        AuthTransportProperties.class,
        AuthCsrfProperties.class
})
public class SecurityConfiguration {

    private static final OAuth2Error EXPIRED_TOKEN_ERROR =
            new OAuth2Error(
                    "access_token_expired",
                    "The access token has expired",
                    null
            );

    private static final OAuth2Error INVALID_CLAIMS_ERROR =
            new OAuth2Error(
                    "access_token_invalid",
                    "The access token claims are invalid",
                    null
            );

    @Bean
    @ConditionalOnWebApplication(
            type = ConditionalOnWebApplication.Type.SERVLET
    )
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationEntryPoint authenticationEntryPoint,
            BearerTokenResolver bearerTokenResolver,
            AuthTransportProperties transportProperties,
            AuthCsrfProperties csrfProperties,
            UrlBasedCorsConfigurationSource corsConfigurationSource,
            CookieCsrfTokenRepository csrfTokenRepository,
            ApiAccessDeniedHandler accessDeniedHandler,
            Environment environment
    ) throws Exception {

        if (transportProperties.requireHttps()) {
            http.redirectToHttps(withDefaults());
        }

        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .csrf(csrf -> csrf.csrfTokenRepository(csrfTokenRepository)
                    .csrfTokenRequestHandler(new SpaCsrfTokenRequestHandler())
                    // JWT authentication happens on every request. Only the JSON login/logout
                    // controllers rotate CSRF, not routine authentication of an existing cookie.
                    .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy())
                    .withObjectPostProcessor(new ObjectPostProcessor<CsrfFilter>() {
                        @Override
                        public <O extends CsrfFilter> O postProcess(O filter) {
                            // Resource-server auto-configuration exempts bearer-resolved requests.
                            // Our bearer resolver reads ambient cookies, so NO unsafe request is exempt.
                            filter.setRequireCsrfProtectionMatcher(CsrfFilter.DEFAULT_CSRF_MATCHER);
                            return filter;
                        }
                    }))
                .addFilterBefore(new TrustedOriginFilter(csrfProperties, accessDeniedHandler), CsrfFilter.class)

                .sessionManagement(
                        session ->
                                session.sessionCreationPolicy(
                                        SessionCreationPolicy.STATELESS
                                )
                )

                .authorizeHttpRequests(authorize -> {
                    if (environment.matchesProfiles("ai-local")
                            && environment.getProperty("app.auth.local-qa.enabled", Boolean.class, false)) {
                        authorize.requestMatchers(POST, "/api/v1/auth/local-qa/login")
                                .access((authentication, context) -> new AuthorizationDecision(
                                        localAddress(context.getRequest().getRemoteAddr())));
                    }
                    if (environment.matchesProfiles("ai-local")
                            && environment.getProperty("app.news.enabled", Boolean.class, false)) {
                        authorize.requestMatchers(GET, "/api/v1/news/articles", "/api/v1/news/articles/*",
                                        "/api/v1/news/articles/*/illustration.svg")
                                .access((authentication, context) -> new AuthorizationDecision(
                                        localAddress(context.getRequest().getRemoteAddr())))
                                .requestMatchers(POST, "/api/v1/news/articles/import",
                                        "/api/v1/news/articles/*/reanalyze", "/api/v1/news/articles/*/compare-mapping",
                                        "/api/v1/news/articles/*/illustration")
                                .access((authentication, context) -> new AuthorizationDecision(
                                        localAddress(context.getRequest().getRemoteAddr())));
                    }
                    authorize

                        // 개발 환경 API 문서
                        .requestMatchers(
                                "/swagger-ui.html",
                                "/swagger-ui/**",
                                "/v3/api-docs",
                                "/v3/api-docs/**",
                                "/v3/api-docs.yaml"
                        ).permitAll()

                        // 인증 API는 로그인하지 않은 사용자도 접근 가능
                        .requestMatchers(GET, "/api/v1/auth/csrf").permitAll()
                        .requestMatchers(
                                POST,
                                "/api/v1/auth/sejong/login",
                                "/api/v1/auth/refresh",
                                "/api/v1/auth/logout",
                                "/api/v1/auth/recovery"
                        ).permitAll()

                        // 공개 GET API
                        .requestMatchers(
                                GET,
                                "/api/v1/laboratories",
                                "/api/v1/laboratories/*/reviews",
                                "/api/v1/laboratories/*/review-summary",
                                "/api/v1/research-field-categories",
                                "/api/v1/posts",
                                "/api/v1/posts/**",
                                "/api/v1/colleges",
                                "/api/v1/users/*/community-profile"
                        ).permitAll()

                        .requestMatchers(
                                GET,
                                "/api/v1/me"
                        ).authenticated()

                        .requestMatchers(
                                PATCH,
                                "/api/v1/me/profile"
                        ).authenticated()

                        .anyRequest().authenticated();
                })

                .exceptionHandling(
                        exceptions ->
                                exceptions.authenticationEntryPoint(
                                        authenticationEntryPoint
                                )
                                .accessDeniedHandler(accessDeniedHandler)
                )

                .oauth2ResourceServer(
                        resourceServer -> resourceServer
                                .jwt(
                                        jwt ->
                                                jwt.jwtAuthenticationConverter(
                                                        jwtAuthenticationConverter()
                                                )
                                )
                                .bearerTokenResolver(
                                        bearerTokenResolver
                                )
                                .authenticationEntryPoint(
                                        authenticationEntryPoint
                                ).accessDeniedHandler(accessDeniedHandler)
                )

                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable);

        return http.build();
    }

    private boolean localAddress(String address) {
        return "127.0.0.1".equals(address) || "::1".equals(address) || "0:0:0:0:0:0:0:1".equals(address);
    }

    @Bean
    UrlBasedCorsConfigurationSource corsConfigurationSource(AuthCsrfProperties properties) {
        CorsConfiguration configuration = new CorsConfiguration();
        // Keep CORS and CSRF trust aligned using the same exact-origin allowlist.
        configuration.setAllowedOrigins(List.copyOf(properties.allowedOrigins()));
        configuration.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Content-Type", "Accept", "X-XSRF-TOKEN"));
        configuration.setExposedHeaders(List.of("Retry-After", "X-Request-ID"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }

    @Bean
    BearerTokenResolver bearerTokenResolver() {
        return new CookieAccessTokenResolver();
    }

    @Bean
    CookieCsrfTokenRepository csrfTokenRepository(AuthCookieProperties properties) {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(cookie -> cookie.path("/").secure(properties.secure()).sameSite("Lax"));
        return repository;
    }

    @Bean
    SecretKey jwtSecretKey(
            TokenProperties properties
    ) {
        return new SecretKeySpec(
                properties.jwtSecretBytes(),
                "HmacSHA256"
        );
    }

    @Bean
    JwtEncoder jwtEncoder(
            SecretKey jwtSecretKey
    ) {
        return new NimbusJwtEncoder(
                new ImmutableSecret<>(jwtSecretKey)
        );
    }

    @Bean
    JwtDecoder jwtDecoder(
            SecretKey jwtSecretKey
    ) {
        NimbusJwtDecoder decoder =
                NimbusJwtDecoder
                        .withSecretKey(jwtSecretKey)
                        .macAlgorithm(MacAlgorithm.HS256)
                        .build();

        OAuth2TokenValidator<Jwt> validator =
                new DelegatingOAuth2TokenValidator<>(
                        JwtValidators.createDefault(),
                        this::validateRequiredClaims
                );

        decoder.setJwtValidator(validator);

        return decoder;
    }

    private Converter<Jwt, JwtAuthenticationToken>
    jwtAuthenticationConverter() {

        return jwt ->
                new JwtAuthenticationToken(
                        jwt,
                        List.of(
                                new SimpleGrantedAuthority(
                                        "ROLE_"
                                                + jwt.getClaimAsString(
                                                "role"
                                        )
                                )
                        ),
                        jwt.getSubject()
                );
    }

    private OAuth2TokenValidatorResult
    validateRequiredClaims(
            Jwt jwt
    ) {

        if (jwt.getExpiresAt() == null
                || !Instant.now()
                .isBefore(jwt.getExpiresAt())) {

            return OAuth2TokenValidatorResult.failure(
                    EXPIRED_TOKEN_ERROR
            );
        }

        if (!"USER".equals(
                jwt.getClaimAsString("role")
        ) || !isLong(jwt.getSubject())) {

            return OAuth2TokenValidatorResult.failure(
                    INVALID_CLAIMS_ERROR
            );
        }

        return OAuth2TokenValidatorResult.success();
    }

    private boolean isLong(
            String value
    ) {
        if (value == null) {
            return false;
        }

        try {
            Long.parseLong(value);
            return true;
        } catch (NumberFormatException exception) {
            return false;
        }
    }
}
