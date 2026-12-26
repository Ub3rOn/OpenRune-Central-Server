SELECT r.account_id
FROM account_discord_roles r
JOIN accounts a ON a.id = r.account_id
WHERE a.discord_id = ?
ORDER BY r.account_id
