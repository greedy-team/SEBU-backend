CREATE OR REPLACE VIEW news_research_field_tab_mapping AS
SELECT categorized.research_field_id, categorized.category_code
FROM (
    SELECT field_mapping.research_field_id,
           CASE COALESCE(parent_category.code, field_category.code)
               WHEN 'AI_ML' THEN 'AI_DATA'
               WHEN 'DATA_INFORMATION' THEN 'AI_DATA'
               WHEN 'BIOMED_HEALTH' THEN 'BIO_HEALTH'
               WHEN 'MOLECULAR_BIOTECH' THEN 'BIO_HEALTH'
               WHEN 'COMM_NETWORK' THEN 'COMMUNICATION_SYSTEMS'
               WHEN 'SIGNAL_MEDIA' THEN 'COMMUNICATION_SYSTEMS'
               WHEN 'SOFTWARE_COMPUTING' THEN 'COMMUNICATION_SYSTEMS'
               WHEN 'CONTROL_SYSTEMS' THEN 'COMMUNICATION_SYSTEMS'
           END AS category_code
    FROM research_field_category_mapping field_mapping
    JOIN research_field_category field_category ON field_category.id = field_mapping.category_id
    LEFT JOIN research_field_category parent_category ON parent_category.id = field_category.parent_id
) categorized
WHERE categorized.category_code IS NOT NULL
UNION
SELECT id, 'ROBOTICS'
FROM research_field
WHERE id IN (12, 101, 250, 268, 1390)
UNION
SELECT id, 'COMMUNICATION_SYSTEMS'
FROM research_field
WHERE id = 1160;

INSERT INTO news_article_category (article_id, category_code)
SELECT DISTINCT article.id, tab.category_code
FROM news_article article
JOIN news_article_research_field article_field ON article_field.article_id = article.id
JOIN news_research_field_tab_mapping tab ON tab.research_field_id = article_field.research_field_id
LEFT JOIN news_article_category existing
    ON existing.article_id = article.id AND existing.category_code = tab.category_code
WHERE article.status = 'READY'
  AND existing.article_id IS NULL;
