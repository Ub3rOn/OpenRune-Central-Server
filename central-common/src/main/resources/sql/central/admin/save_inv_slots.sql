SELECT slot
FROM {schema}.inventory_objs
WHERE character_id = ? AND inv = ?
ORDER BY slot
