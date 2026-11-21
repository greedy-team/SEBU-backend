package com.sebu.backend.news;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.time.Duration;

@ConfigurationProperties("app.news")
record NewsSettings(String anthropicApiKey, String anthropicModel, Duration timeout, boolean previewEnabled) {}
