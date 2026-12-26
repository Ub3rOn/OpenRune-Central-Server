INSERT INTO {schema}.stats (character_id, stat_id, vis_level, base_level, fine_xp)
VALUES (?, ?, ?, ?, ?)
ON CONFLICT (character_id, stat_id) DO UPDATE
SET vis_level = EXCLUDED.vis_level, base_level = EXCLUDED.base_level, fine_xp = EXCLUDED.fine_xp,
    updated_at = CURRENT_TIMESTAMP
