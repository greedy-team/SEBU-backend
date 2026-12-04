package com.sebu.backend.news;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.time.Duration;

@ConfigurationProperties("app.news")
record NewsSettings(Duration timeout, boolean previewEnabled) {}
