package com.sebu.backend.news;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Configuration(proxyBeanMethods = false)
@Profile("ai-local")
@ConditionalOnProperty(name = "app.news.enabled", havingValue = "true")
@EnableConfigurationProperties(NewsSettings.class)
class NewsConfiguration {
    @Bean
    FilterRegistrationBean<jakarta.servlet.Filter> newsSwaggerCsrfCookie(CookieCsrfTokenRepository tokens) {
        var registration = new FilterRegistrationBean<jakarta.servlet.Filter>((request, response, chain) -> {
            var httpRequest = (HttpServletRequest) request;
            if ("GET".equals(httpRequest.getMethod()) && tokens.loadToken(httpRequest) == null) {
                var token = tokens.generateToken(httpRequest);
                tokens.saveToken(token, httpRequest, (HttpServletResponse) response);
            }
            chain.doFilter(request, response);
        });
        registration.addUrlPatterns("/swagger-ui/index.html");
        return registration;
    }
}
