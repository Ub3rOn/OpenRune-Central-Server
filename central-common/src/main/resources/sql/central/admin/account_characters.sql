SELECT c.id, c.display_name, p.level AS plane, p.world_id, p.last_login, p.online_central_world_id
FROM account_characters c
LEFT JOIN main.character_progress p ON p.character_id = c.id
WHERE c.account_id = ?
ORDER BY c.id ASC
