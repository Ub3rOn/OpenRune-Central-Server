SELECT COALESCE(p.account_id, c.account_id) AS account_id
FROM punishments p
LEFT JOIN account_characters c ON c.id = p.character_id
WHERE p.id = ?
