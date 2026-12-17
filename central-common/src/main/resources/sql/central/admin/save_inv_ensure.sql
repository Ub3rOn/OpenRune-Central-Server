INSERT INTO main.inventories (character_id, inv)
VALUES (?, ?)
ON CONFLICT DO NOTHING
