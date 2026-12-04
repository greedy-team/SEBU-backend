package com.sebu.backend.global.local;

import com.sebu.backend.auth.controller.AuthCookieFactory;
import com.sebu.backend.auth.dto.LoginResponse;
import com.sebu.backend.global.auth.CsrfCookieSupport;
import com.sebu.backend.global.logging.OperationalLog;
import com.sebu.backend.global.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.event.Level;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("ai-local")
@ConditionalOnProperty(name = "app.auth.local-qa.enabled", havingValue = "true")
@RequestMapping("/api/v1/auth/local-qa")
@RequiredArgsConstructor
public class LocalQaAuthController {
    private final LocalQaSessionService sessions;
    private final AuthCookieFactory cookies;
    private final CsrfCookieSupport csrf;

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<LoginResponse>> login(HttpServletRequest request, HttpServletResponse response) {
        var session = sessions.login();
        csrf.renew(request, response);
        OperationalLog.auth(OperationalLog.Auth.LOGIN, OperationalLog.Outcome.SUCCESS,
                "LOCAL_QA_AUTHENTICATED", false, Level.INFO, null);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE,
                        cookies.access(session.accessToken(), session.expiresIn()).toString(),
                        cookies.refresh(session.refreshToken(), session.refreshExpiresIn()).toString(),
                        cookies.deleteRecovery().toString())
                .body(ApiResponse.success(LoginResponse.authenticated(session)));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.status(503).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure("LOCAL_QA_UNAVAILABLE", "로컬 테스트 계정이 준비되지 않았어요."));
    }
}
