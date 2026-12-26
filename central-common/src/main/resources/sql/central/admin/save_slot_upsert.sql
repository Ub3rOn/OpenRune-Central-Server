INSERT INTO {schema}.inventory_objs (character_id, inv, slot, obj, count, vars)
VALUES (?, ?, ?, ?, ?, ?)
ON CONFLICT (character_id, inv, slot) DO UPDATE
SET obj = EXCLUDED.obj, count = EXCLUDED.count, vars = EXCLUDED.vars
