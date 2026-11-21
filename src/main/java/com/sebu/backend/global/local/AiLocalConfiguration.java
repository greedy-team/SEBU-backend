package com.sebu.backend.global.local;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Prevent accidental school authentication from the isolated news workspace. */
@Configuration(proxyBeanMethods = false)
@Profile("ai-local")
public class AiLocalConfiguration {
    @Bean
    static BeanFactoryPostProcessor aiLocalDestinationGuard(Environment environment) {
        return beanFactory -> {
            String[] profiles = environment.getActiveProfiles();
            String url = environment.getProperty("spring.datasource.url", "");
            String prefix = "jdbc:mysql://127.0.0.1:13306/sebu_ai_local?";
            String flywayUrl = environment.getProperty("spring.flyway.url", url);
            if (profiles.length != 1 || !profiles[0].equals("ai-local")
                    || !url.startsWith(prefix) || !flywayUrl.equals(url)) {
                throw new IllegalStateException("ai-local requires its dedicated local MySQL and no other active profile.");
            }
        };
    }

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> aiLocalAuthenticationBlocker() {
        var registration = new FilterRegistrationBean<OncePerRequestFilter>();
        registration.setFilter(new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws ServletException, IOException {
                String path = request.getServletPath();
                if (path.startsWith("/api/v1/auth/sejong/") || path.equals("/api/v1/auth/recovery")) {
                    response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                    response.setContentType("application/json");
                    response.setCharacterEncoding("UTF-8");
                    response.getWriter().write("{\"success\":false,\"data\":null,\"error\":{\"code\":\"LOCAL_AUTH_DISABLED\",\"message\":\"School authentication is disabled in ai-local.\"}}");
                    return;
                }
                chain.doFilter(request, response);
            }
        });
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
