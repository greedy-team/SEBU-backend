package com.sebu.backend.global.local;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.flyway.FlywayDataSource;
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
    static final String LOCAL_JDBC_URL = "jdbc:mysql://127.0.0.1:13306/sebu_ai_local"
            + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul&characterEncoding=UTF-8";

    @Bean
    static BeanFactoryPostProcessor aiLocalDestinationGuard(Environment environment) {
        return beanFactory -> {
            String[] profiles = environment.getActiveProfiles();
            String url = environment.getProperty("spring.datasource.url", LOCAL_JDBC_URL);
            String flywayUrl = environment.getProperty("spring.flyway.url", LOCAL_JDBC_URL);
            if (profiles.length != 1 || !profiles[0].equals("ai-local")
                    || !LOCAL_JDBC_URL.equals(url) || !LOCAL_JDBC_URL.equals(flywayUrl)) {
                throw new IllegalStateException("ai-local requires its dedicated local MySQL and no other active profile.");
            }
        };
    }

    @Bean(destroyMethod = "close")
    @FlywayDataSource
    HikariDataSource aiLocalDataSource(Environment environment) {
        // Build the pool directly so inherited Spring settings cannot change its destination.
        var dataSource = new HikariDataSource();
        dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        dataSource.setJdbcUrl(LOCAL_JDBC_URL);
        dataSource.setUsername("sebu_ai_local");
        dataSource.setPassword(environment.getRequiredProperty("V2_DB_PASSWORD"));
        return dataSource;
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
