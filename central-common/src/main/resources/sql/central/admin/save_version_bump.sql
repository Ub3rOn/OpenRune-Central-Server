UPDATE {schema}.character_progress
SET save_version = save_version + 1
WHERE character_id = ?
