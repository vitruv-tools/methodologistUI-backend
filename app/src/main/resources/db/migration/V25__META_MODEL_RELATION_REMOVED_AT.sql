-- A relation of a removed meta model is kept as removed, so restoring the meta model brings it back.
ALTER TABLE meta_model_relation
    ADD COLUMN removed_at TIMESTAMP WITHOUT TIME ZONE;
