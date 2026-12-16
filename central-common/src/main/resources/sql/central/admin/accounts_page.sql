SELECT a.id, a.account_name AS username, a.rights, a.created_at,
       (SELECT MAX(p.last_login) FROM account_characters c JOIN main.character_progress p ON p.character_id = c.id WHERE c.account_id = a.id) AS last_login,
       EXISTS (
           SELECT 1 FROM account_characters c
           JOIN main.character_progress p ON p.character_id = c.id
           WHERE c.account_id = a.id AND p.online_central_world_id IS NOT NULL
       ) AS online
FROM accounts a
WHERE (?::text IS NULL OR a.account_name ILIKE ? ESCAPE '\')
ORDER BY a.id DESC
LIMIT ? OFFSET ?
