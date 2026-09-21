-- ============================================================================
-- V2: Roles table + seed data
-- ============================================================================
-- Roles are system-defined constants, seeded here in SQL (not in Java DataSeeder)
-- because they must exist before any user can be created (user_roles has FK to roles).
-- This guarantees roles exist even in migration-only CI/CD pipeline runs.

CREATE TABLE roles (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    name        VARCHAR(50) NOT NULL,
    description VARCHAR(255),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT uk_roles_name UNIQUE (name)
);

-- Seed the two required roles
INSERT INTO roles (name, description) VALUES
    ('ROLE_USER',  'Standard user — can create payments and view own history'),
    ('ROLE_ADMIN', 'Administrator — can view all payments, issue refunds, query ledger');
