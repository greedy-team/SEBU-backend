CREATE TABLE news_article_category (
    article_id BIGINT NOT NULL,
    category_code VARCHAR(32) NOT NULL,
    CONSTRAINT pk_news_article_category PRIMARY KEY (article_id, category_code),
    CONSTRAINT fk_news_article_category_article FOREIGN KEY (article_id) REFERENCES news_article (id) ON DELETE CASCADE
);
CREATE INDEX idx_news_article_category_code ON news_article_category (category_code, article_id);

INSERT INTO news_article_category (article_id, category_code)
SELECT article_id, 'ROBOTICS' FROM news_article_research_field WHERE research_field_id = 101;
