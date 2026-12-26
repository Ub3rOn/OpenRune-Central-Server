SELECT inv, slot, obj, count
FROM {schema}.inventory_objs
WHERE character_id = ?
ORDER BY inv, slot
