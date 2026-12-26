SELECT obj, count, vars
FROM {schema}.inventory_objs
WHERE character_id = ? AND inv = ? AND slot = ?
