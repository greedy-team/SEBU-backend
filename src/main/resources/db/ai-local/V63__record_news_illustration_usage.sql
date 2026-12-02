CREATE TABLE news_illustration_usage (
    attempt_token CHAR(36) NOT NULL,
    article_id BIGINT NOT NULL,
    model_id VARCHAR(160) NOT NULL,
    elapsed_ms BIGINT NOT NULL,
    input_tokens BIGINT NOT NULL,
    output_tokens BIGINT NOT NULL,
    recorded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT pk_news_illustration_usage PRIMARY KEY (attempt_token),
    CONSTRAINT fk_news_illustration_usage_article FOREIGN KEY (article_id) REFERENCES news_article(id) ON DELETE CASCADE,
    CONSTRAINT ck_news_illustration_usage_nonnegative CHECK (elapsed_ms >= 0 AND input_tokens >= 0 AND output_tokens >= 0)
);
