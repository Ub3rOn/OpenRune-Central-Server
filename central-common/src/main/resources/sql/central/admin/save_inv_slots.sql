SELECT slot
FROM main.inventory_objs
WHERE character_id = ? AND inv = ?
ORDER BY slot
