INSERT INTO news_article_category (article_id, category_code)
SELECT DISTINCT article.id, 'ROBOTICS'
FROM news_article article
JOIN news_article_research_field field_link ON field_link.article_id = article.id
LEFT JOIN news_article_category existing
    ON existing.article_id = article.id AND existing.category_code = 'ROBOTICS'
WHERE article.status = 'READY'
  AND field_link.research_field_id IN (250, 268)
  AND existing.article_id IS NULL;
