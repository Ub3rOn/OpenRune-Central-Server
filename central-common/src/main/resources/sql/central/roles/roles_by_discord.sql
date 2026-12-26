SELECT r.account_id, r.wanted, r.managed, a.discord_id, r.applied_discord_id, r.strip_roles, r.updated_at::text, a.rights,
       (SELECT c.display_name FROM account_characters c WHERE c.account_id = a.id ORDER BY c.id LIMIT 1)
FROM account_discord_roles r
JOIN accounts a ON a.id = r.account_id
WHERE a.discord_id = ? OR r.applied_discord_id = ?
ORDER BY r.account_id
