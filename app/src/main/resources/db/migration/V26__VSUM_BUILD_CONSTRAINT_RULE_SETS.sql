-- Names of the constraint rule sets a build was made with, so the asynchronous build result can
-- report them. NULL for builds made before this column existed and for builds of a version's copies.
ALTER TABLE vsum_build
    ADD COLUMN constraint_rule_sets JSONB;
