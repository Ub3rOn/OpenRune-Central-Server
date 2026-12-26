SELECT save_version, online_central_world_id,
       last_online_save_at > now() - interval '10 minutes' AS recently_online
FROM {schema}.character_progress
WHERE character_id = ?
FOR UPDATE
