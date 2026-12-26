SELECT stat_id, vis_level, base_level, fine_xp
FROM {schema}.stats
WHERE character_id = ?
ORDER BY stat_id
