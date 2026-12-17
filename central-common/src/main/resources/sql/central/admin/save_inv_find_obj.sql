SELECT slot, count
FROM main.inventory_objs
WHERE character_id = ? AND inv = ? AND obj = ?
ORDER BY slot
