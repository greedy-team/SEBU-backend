CREATE TABLE laboratory_recommendation (
    user_id BIGINT NOT NULL,
    preference_version BIGINT NOT NULL,
    result_json JSON NOT NULL,
    CONSTRAINT pk_laboratory_recommendation PRIMARY KEY (user_id),
    CONSTRAINT fk_laboratory_recommendation_preference
        FOREIGN KEY (user_id) REFERENCES laboratory_preference(user_id) ON DELETE CASCADE,
    CONSTRAINT ck_laboratory_recommendation_version CHECK (preference_version > 0)
);
