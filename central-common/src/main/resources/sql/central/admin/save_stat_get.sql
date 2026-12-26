SELECT base_level, fine_xp
FROM {schema}.stats
WHERE character_id = ? AND stat_id = ?
