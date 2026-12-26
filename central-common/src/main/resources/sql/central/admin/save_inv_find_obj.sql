SELECT slot, count
FROM {schema}.inventory_objs
WHERE character_id = ? AND inv = ? AND obj = ?
ORDER BY slot
