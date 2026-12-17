SELECT 1 AS hit
FROM sessions
WHERE account_id = ? AND (character_id = ? OR character_id IS NULL)
LIMIT 1
