-- Disposable generated results could also quote the removed source. Preferences and source reviews are retained.
DELETE FROM laboratory_recommendation WHERE JSON_CONTAINS_PATH(result_json, 'one', '$.reviews');
