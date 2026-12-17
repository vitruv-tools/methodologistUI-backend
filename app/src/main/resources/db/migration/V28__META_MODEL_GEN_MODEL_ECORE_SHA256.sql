-- The sha256 of the Ecore a meta model's GenModel was generated from. Saving a project's Ecore no
-- longer regenerates the GenModel; downloading it does, if the Ecore changed since.
ALTER TABLE meta_model
    ADD COLUMN gen_model_ecore_sha256 VARCHAR(255);

-- Until now every Ecore save regenerated the GenModel, so every GenModel matches its Ecore.
UPDATE meta_model m
SET gen_model_ecore_sha256 = f.sha256
FROM file_storage f
WHERE f.id = m.ecore_file_id;
