-- Federated OAuth2 users (GitHub / Google) with deterministic RBAC/department provisioning
CREATE TABLE IF NOT EXISTS federated_users (
    id               BIGSERIAL    PRIMARY KEY,
    provider         VARCHAR(32)  NOT NULL,
    provider_subject VARCHAR(160) NOT NULL,
    email            VARCHAR(255),
    display_name     VARCHAR(200) NOT NULL,
    app_subject      VARCHAR(120) NOT NULL,
    department_id    VARCHAR(64)  NOT NULL DEFAULT 'TI',
    roles_csv        VARCHAR(255) NOT NULL DEFAULT 'ROLE_EMPLOYEE',
    active           BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_login_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_federated_users_provider_subject UNIQUE (provider, provider_subject),
    CONSTRAINT uk_federated_users_app_subject UNIQUE (app_subject),
    CONSTRAINT chk_federated_users_provider CHECK (provider IN ('GITHUB', 'GOOGLE'))
);

CREATE INDEX IF NOT EXISTS idx_federated_users_email
    ON federated_users (LOWER(email))
    WHERE email IS NOT NULL;
