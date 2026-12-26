INSERT INTO account_discord_roles (account_id, wanted, managed)
VALUES (?, ?, ?)
ON CONFLICT (account_id) DO UPDATE SET
    wanted = EXCLUDED.wanted,
    managed = EXCLUDED.managed,
    -- Without a Discord user there is nobody to strip, and a later first link must not lose roles.
    strip_roles = CASE
        WHEN account_discord_roles.applied_discord_id IS NOT NULL OR EXISTS (
            SELECT 1 FROM accounts a
            WHERE a.id = account_discord_roles.account_id AND NULLIF(a.discord_id, '') IS NOT NULL
        )
        THEN ARRAY(
            SELECT unnest(account_discord_roles.strip_roles)
            UNION
            (SELECT unnest(account_discord_roles.managed) EXCEPT SELECT unnest(EXCLUDED.managed))
        )
        ELSE '{}'
    END,
    updated_at = CURRENT_TIMESTAMP
