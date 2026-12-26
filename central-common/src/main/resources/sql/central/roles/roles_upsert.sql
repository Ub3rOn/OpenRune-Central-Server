INSERT INTO account_discord_roles (account_id, wanted, managed, applied_discord_id)
VALUES (?, ?, ?, ?)
ON CONFLICT (account_id) DO UPDATE SET
    wanted = EXCLUDED.wanted,
    managed = EXCLUDED.managed,
    applied_discord_id = EXCLUDED.applied_discord_id,
    updated_at = CURRENT_TIMESTAMP
