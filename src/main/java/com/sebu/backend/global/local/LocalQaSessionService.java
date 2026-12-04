package com.sebu.backend.global.local;

import com.sebu.backend.auth.service.AuthSessionIssuer;
import com.sebu.backend.auth.service.AuthSessionService;
import com.sebu.backend.user.repository.AppUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** Only the synthetic user already used by the isolated local review fixtures. */
@Service
@Profile("ai-local")
@ConditionalOnProperty(name = "app.auth.local-qa.enabled", havingValue = "true")
@RequiredArgsConstructor
public class LocalQaSessionService {
    static final long QA_USER_ID = 90010L;
    private final AppUserRepository users;
    private final AuthSessionIssuer sessions;
    private final Clock clock;

    @Transactional
    public AuthSessionService.LoginSession login() {
        var user = users.findByIdForUpdate(QA_USER_ID)
                .filter(candidate -> !candidate.isDeleted()
                        && candidate.getProvider() == null
                        && candidate.getProviderUserId() == null
                        && "qa90010@example.invalid".equals(candidate.getEmail()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "로컬 테스트 계정이 준비되지 않았어요."));
        return sessions.issue(user, false, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }
}
