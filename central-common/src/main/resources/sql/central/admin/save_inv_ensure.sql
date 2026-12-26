INSERT INTO {schema}.inventories (character_id, inv)
VALUES (?, ?)
ON CONFLICT DO NOTHING
