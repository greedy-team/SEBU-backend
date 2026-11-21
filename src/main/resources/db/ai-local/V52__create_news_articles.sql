CREATE TABLE news_article (
    id BIGINT NOT NULL AUTO_INCREMENT,
    original_url VARCHAR(255) NOT NULL,
    original_title VARCHAR(500),
    published_date DATE,
    status VARCHAR(16) NOT NULL,
    attempt_token VARCHAR(36),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    failure_stage VARCHAR(24),
    error_code VARCHAR(60),
    source_name VARCHAR(100),
    authors_json TEXT,
    license_url VARCHAR(255),
    image_json TEXT,
    body TEXT,
    summary_json TEXT,
    keywords_json TEXT,
    preview BOOLEAN NOT NULL DEFAULT FALSE,
    model_id VARCHAR(160),
    claude_elapsed_ms BIGINT,
    input_tokens BIGINT,
    output_tokens BIGINT,
    processing_ms BIGINT,
    CONSTRAINT pk_news_article PRIMARY KEY (id),
    CONSTRAINT uk_news_article_original_url UNIQUE (original_url),
    CONSTRAINT ck_news_article_status CHECK (status IN ('PROCESSING', 'READY', 'FAILED'))
);
CREATE INDEX idx_news_article_status_date ON news_article (status, published_date, id);

CREATE TABLE news_article_research_field (
    article_id BIGINT NOT NULL,
    research_field_id BIGINT NOT NULL,
    position_no INT NOT NULL,
    reason VARCHAR(600) NOT NULL,
    CONSTRAINT pk_news_article_research_field PRIMARY KEY (article_id, research_field_id),
    CONSTRAINT uk_news_article_field_position UNIQUE (article_id, position_no),
    CONSTRAINT fk_news_article_field_article FOREIGN KEY (article_id) REFERENCES news_article (id) ON DELETE CASCADE,
    CONSTRAINT fk_news_article_field_research FOREIGN KEY (research_field_id) REFERENCES research_field (id) ON DELETE CASCADE
);
