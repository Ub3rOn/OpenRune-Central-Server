SELECT a.discord_id FROM account_discord_roles r JOIN accounts a ON a.id = r.account_id
UNION
SELECT applied_discord_id FROM account_discord_roles
