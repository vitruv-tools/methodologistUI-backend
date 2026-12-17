-- Keycloak's ID of a user, the sub claim of their tokens. Users are matched by it, so a username or
-- email changed in Keycloak keeps the user's row. An existing row gets it on the user's next
-- sign-in, matched by username as before.
ALTER TABLE usr
    ADD COLUMN keycloak_id VARCHAR(255);

-- A removed account keeps its ID, and the same Keycloak user may sign in again and get a new row, so
-- only active rows must be unique.
CREATE UNIQUE INDEX uq_usr_keycloak_id_active ON usr (keycloak_id) WHERE removed_at IS NULL;
