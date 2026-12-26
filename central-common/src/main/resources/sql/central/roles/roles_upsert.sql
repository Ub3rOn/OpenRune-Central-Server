INSERT INTO account_discord_roles (account_id, wanted, managed)
VALUES (?, ?, ?)
ON CONFLICT (account_id) DO UPDATE SET
    wanted = EXCLUDED.wanted,
    managed = EXCLUDED.managed,
    updated_at = CURRENT_TIMESTAMP
