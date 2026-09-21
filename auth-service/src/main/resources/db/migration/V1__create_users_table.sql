-- ============================================================================
-- V1: Users table — core identity store
-- ============================================================================
-- UUID primary keys prevent enumeration attacks (can't guess user_id = 5, 6, 7...)
-- TIMESTAMPTZ (not TIMESTAMP) ensures timezone-aware storage across regions
-- Unique constraints on username + email enforced at DB level, not just app level

CREATE TABLE users (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    username      VARCHAR(50)  NOT NULL,
    email         VARCHAR(255) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    enabled       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),

    CONSTRAINT uk_users_username UNIQUE (username),
    CONSTRAINT uk_users_email    UNIQUE (email)
);
