SELECT obj, count, vars
FROM main.inventory_objs
WHERE character_id = ? AND inv = ? AND slot = ?
