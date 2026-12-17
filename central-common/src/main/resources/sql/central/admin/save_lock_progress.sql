SELECT save_version, online_central_world_id
FROM main.character_progress
WHERE character_id = ?
FOR UPDATE
