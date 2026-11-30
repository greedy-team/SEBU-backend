-- Local AI development only; deliberately not in db/migration.
CREATE TABLE laboratory_preference (
    user_id BIGINT NOT NULL,
    preference_version BIGINT NOT NULL,
    research_intensity VARCHAR(30) NOT NULL,
    compensation VARCHAR(30) NOT NULL,
    atmosphere VARCHAR(30) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT pk_laboratory_preference PRIMARY KEY (user_id),
    CONSTRAINT fk_laboratory_preference_user FOREIGN KEY (user_id) REFERENCES app_user(id) ON DELETE CASCADE,
    CONSTRAINT ck_laboratory_preference_version CHECK (preference_version > 0)
);
CREATE TABLE laboratory_preference_tag (
    user_id BIGINT NOT NULL,
    tag VARCHAR(50) NOT NULL,
    CONSTRAINT pk_laboratory_preference_tag PRIMARY KEY (user_id, tag),
    CONSTRAINT fk_laboratory_preference_tag FOREIGN KEY (user_id) REFERENCES laboratory_preference(user_id) ON DELETE CASCADE
);
