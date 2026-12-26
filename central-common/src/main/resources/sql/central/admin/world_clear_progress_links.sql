UPDATE {schema}.character_progress
SET world_id = CASE WHEN world_id = ? THEN NULL ELSE world_id END,
    online_central_world_id = CASE WHEN online_central_world_id = ? THEN NULL ELSE online_central_world_id END
WHERE world_id = ? OR online_central_world_id = ?
