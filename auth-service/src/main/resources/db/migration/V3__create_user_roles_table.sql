-- ============================================================================
-- V3: User-Roles join table — many-to-many relationship
-- ============================================================================
-- Composite PK (user_id, role_id) — no surrogate id needed.
-- The pair is naturally unique and the PK automatically creates an index
-- on (user_id, role_id), which is the exact query pattern: "find all roles for user X".
-- ON DELETE CASCADE: if a user or role is deleted, assignments are cleaned up.

CREATE TABLE user_roles (
    user_id UUID NOT NULL REFERENCES users(id)  ON DELETE CASCADE,
    role_id UUID NOT NULL REFERENCES roles(id)  ON DELETE CASCADE,

    PRIMARY KEY (user_id, role_id)
);
